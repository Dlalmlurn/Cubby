package cn.cubby.retention;

import cn.cubby.api.model.RetentionSmsResult;
import cn.cubby.common.BusinessException;
import cn.cubby.common.JobSchedule;
import cn.cubby.common.external.SmsDelivery;
import cn.cubby.common.external.SmsService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import static cn.cubby.common.ErrorCode.*;

/** C01 滞留提醒与超期筛选：定时扫描和工作人员人工催领。 */
@Service
class RetentionReminder {
    private static final Logger log = LoggerFactory.getLogger(RetentionReminder.class);
    private static final int BATCH_SIZE = 100;

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final SmsService sms;
    private final int smsTimeout;
    private final Map<String, KeyLock> locks = new HashMap<>();

    RetentionReminder(JdbcTemplate db, TransactionTemplate tx, Clock clock, SmsService sms,
                      @Value("${cubby.mock.sms-timeout-ms}") int smsTimeout) {
        this.db = db;
        this.tx = tx;
        this.clock = clock;
        this.sms = sms;
        this.smsTimeout = smsTimeout;
    }

    /** 同一包裹的自动和人工催领在单实例内串行，发送短信期间不占用数据库锁。 */
    private static final class KeyLock {
        final ReentrantLock lock = new ReentrantLock();
        int users;
    }

    private <T> T withLock(String parcelId, Supplier<T> action) {
        KeyLock entry;
        synchronized (locks) {
            entry = locks.computeIfAbsent(parcelId, key -> new KeyLock());
            entry.users++;
        }
        entry.lock.lock();
        try {
            return action.get();
        } finally {
            entry.lock.unlock();
            synchronized (locks) {
                if (--entry.users == 0) locks.remove(parcelId, entry);
            }
        }
    }

    private enum Outcome { SENT, FAILED, SKIPPED }

    private record Prepared(boolean reused, LocalDateTime remindTime, LocalDateTime sentTime,
                            String mobile, String message) {
        static Prepared reused(LocalDateTime remindTime, LocalDateTime sentTime) {
            return new Prepared(true, remindTime, sentTime, null, null);
        }

        static Prepared send(LocalDateTime remindTime, String mobile, String message) {
            return new Prepared(false, remindTime, null, mobile, message);
        }
    }

    private record ParcelState(String parcelId, int status, LocalDateTime shelvedTime, LocalDateTime remindTime,
                               LocalDateTime expireTime, String mobile, String pickupCode, String shelfNo, int layerNo,
                               boolean occupying, Integer exceptionStatus, boolean refused, boolean attempted,
                               LocalDateTime sentTime) {
        boolean blocked() {
            return refused || exceptionStatus != null && exceptionStatus <= 1;
        }

        boolean ready() {
            return status == 0 && shelvedTime != null;
        }

        boolean inWindow(LocalDateTime now) {
            return !now.isBefore(remindTime) && !now.isAfter(expireTime);
        }

        String location() {
            return RetentionSupport.location(shelfNo, layerNo, shelvedTime, occupying);
        }
    }

    private static BusinessException notReady() {
        return new BusinessException(404, PARCEL_NOT_READY, "请核对包裹编号和在库状态！");
    }

    private static BusinessException blocked() {
        return new BusinessException(409, RETENTION_BLOCKED, "请先核查拒收申请或调查记录！");
    }

    private ParcelState lock(String parcelId) {
        return db.query("""
                SELECT p.parcel_id,p.parcel_status,p.shelved_time,p.remind_time,p.expire_time,p.recipient_mobile,
                       p.pickup_code,p.shelf_no,p.layer_no,p.is_occupying,p.exception_status,
                       EXISTS(SELECT 1 FROM refusal_request r WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL)
                           AS refused,
                       s.first_attempt_time,s.sent_time
                FROM parcel p LEFT JOIN retention_sms s ON s.parcel_id=p.parcel_id
                WHERE p.parcel_id=? FOR UPDATE OF p
                """, (rs, n) -> new ParcelState(rs.getString("parcel_id"), rs.getInt("parcel_status"),
                rs.getObject("shelved_time", LocalDateTime.class),
                rs.getObject("remind_time", LocalDateTime.class), rs.getObject("expire_time", LocalDateTime.class),
                rs.getString("recipient_mobile"), rs.getString("pickup_code"), rs.getString("shelf_no"),
                rs.getInt("layer_no"), rs.getBoolean("is_occupying"),
                rs.getObject("exception_status", Integer.class), rs.getBoolean("refused"),
                rs.getObject("first_attempt_time", LocalDateTime.class) != null,
                rs.getObject("sent_time", LocalDateTime.class)), parcelId).stream().findFirst().orElse(null);
    }

    private boolean deliver(String mobile, String message, int timeout) {
        try {
            return new SmsDelivery(sms, timeout).send(mobile, message);
        } catch (RuntimeException ex) {
            log.warn("滞留提醒短信调用失败", ex);
            return false;
        }
    }

    @EventListener
    public void onRetentionScan(JobSchedule.RetentionScan event) {
        int sent = 0, failed = 0, skipped = 0;
        try {
            String last = null;
            while (true) {
                LocalDateTime now = RetentionSupport.now(clock);
                List<String> batch = candidates(last, now);
                if (batch.isEmpty()) break;
                for (String id : batch) {
                    try {
                        Outcome outcome = withLock(id, () -> sendAutomatic(id));
                        switch (outcome) {
                            case SENT -> sent++;
                            case FAILED -> failed++;
                            case SKIPPED -> skipped++;
                        }
                    } catch (RuntimeException ex) {
                        failed++;
                        log.warn("滞留提醒扫描单件处理失败 parcelId={}", id, ex);
                    }
                }
                last = batch.get(batch.size() - 1);
                if (batch.size() < BATCH_SIZE) break;
            }
        } catch (RuntimeException ex) {
            log.error("滞留提醒扫描失败", ex);
        }
        log.info("滞留提醒扫描结束 sent={} failed={} skipped={}", sent, failed, skipped);
    }

    private List<String> candidates(String last, LocalDateTime now) {
        var sql = new StringBuilder("""
                SELECT p.parcel_id FROM parcel p
                WHERE p.parcel_status=0 AND p.shelved_time IS NOT NULL
                  AND p.remind_time<=? AND p.expire_time>=?
                  AND (p.exception_status IS NULL OR p.exception_status NOT IN (0,1))
                  AND NOT EXISTS (SELECT 1 FROM refusal_request r
                    WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL)
                  AND NOT EXISTS (SELECT 1 FROM retention_sms s WHERE s.parcel_id=p.parcel_id)
                """);
        var args = new ArrayList<Object>();
        args.add(now);
        args.add(now);
        if (last != null) {
            sql.append(" AND p.parcel_id>?");
            args.add(last);
        }
        sql.append(" ORDER BY p.parcel_id LIMIT ").append(BATCH_SIZE);
        return db.queryForList(sql.toString(), String.class, args.toArray());
    }

    private Outcome sendAutomatic(String parcelId) {
        Prepared prepared;
        try {
            prepared = tx.execute(status -> {
                LocalDateTime now = RetentionSupport.now(clock);
                ParcelState p = lock(parcelId);
                if (p == null || !p.ready() || p.blocked() || p.attempted() || !p.inWindow(now)) return null;
                int inserted = db.update("""
                        INSERT INTO retention_sms(parcel_id,first_attempt_time) VALUES (?,?)
                        ON CONFLICT (parcel_id) DO NOTHING
                        """, parcelId, now);
                if (inserted == 0) return null;
                return Prepared.send(p.remindTime(), p.mobile(),
                        RetentionSupport.smsMessage(p.pickupCode(), p.location(), p.expireTime()));
            });
        } catch (RuntimeException ex) {
            log.warn("滞留提醒登记首次尝试失败 parcelId={}", parcelId, ex);
            return Outcome.FAILED;
        }
        if (prepared == null) return Outcome.SKIPPED;
        if (!deliver(prepared.mobile(), prepared.message(), smsTimeout)) {
            log.warn("滞留提醒短信发送失败 parcelId={}", parcelId);
            return Outcome.FAILED;
        }
        try {
            LocalDateTime sentAt = RetentionSupport.now(clock);
            int updated = db.update("UPDATE retention_sms SET sent_time=? WHERE parcel_id=? AND sent_time IS NULL",
                    sentAt, parcelId);
            if (updated != 1) log.warn("滞留提醒成功时间未更新 parcelId={}", parcelId);
        } catch (RuntimeException ex) {
            log.error("滞留提醒成功时间保存失败 parcelId={}", parcelId, ex);
        }
        return Outcome.SENT;
    }

    RetentionSmsResult remind(String parcelId) {
        long start = System.nanoTime();
        return withLock(parcelId, () -> {
            Prepared prepared;
            try {
                prepared = tx.execute(status -> {
                    LocalDateTime now = RetentionSupport.now(clock);
                    ParcelState p = lock(parcelId);
                    if (p == null || !p.ready()) throw notReady();
                    if (p.blocked()) throw blocked();
                    if (!p.inWindow(now)) throw new BusinessException(409, OUTSIDE_WINDOW, "当前不在提醒时段内！");
                    if (p.attempted() && p.sentTime() != null) return Prepared.reused(p.remindTime(), p.sentTime());
                    if (!p.attempted()) {
                        int inserted = db.update("""
                                INSERT INTO retention_sms(parcel_id,first_attempt_time) VALUES (?,?)
                                ON CONFLICT (parcel_id) DO NOTHING
                                """, parcelId, now);
                        if (inserted == 0) {
                            ParcelState again = lock(parcelId);
                            if (again != null && again.sentTime() != null) {
                                return Prepared.reused(again.remindTime(), again.sentTime());
                            }
                        }
                    }
                    return Prepared.send(p.remindTime(), p.mobile(),
                            RetentionSupport.smsMessage(p.pickupCode(), p.location(), p.expireTime()));
                });
            } catch (BusinessException ex) {
                throw ex;
            } catch (DataAccessException | TransactionException ex) {
                log.error("人工催领登记失败 parcelId={}", parcelId, ex);
                throw new BusinessException(500, RETENTION_FAILED, "提交失败，请重试！");
            }
            if (prepared.reused()) {
                return new RetentionSmsResult(parcelId, RetentionSupport.offset(prepared.remindTime(), clock),
                        RetentionSupport.offset(prepared.sentTime(), clock), true,
                        RetentionSmsResult.SmsResultEnum.SKIPPED);
            }
            int remaining = (int) Math.max(0, 1900 - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            if (!deliver(prepared.mobile(), prepared.message(), Math.min(smsTimeout, remaining))) {
                log.warn("人工催领短信发送失败 parcelId={}", parcelId);
                throw new BusinessException(502, SMS_FAILED, "短信发送失败，请核实后人工催领！");
            }
            LocalDateTime sentAt;
            try {
                sentAt = RetentionSupport.now(clock);
                int updated = db.update("UPDATE retention_sms SET sent_time=? WHERE parcel_id=? AND sent_time IS NULL",
                        sentAt, parcelId);
                if (updated != 1) throw new IllegalStateException("未更新成功时间");
            } catch (RuntimeException ex) {
                log.error("人工催领成功时间保存失败 parcelId={}", parcelId, ex);
                throw new BusinessException(500, SMS_SAVE_FAILED, "请先核实短信发送情况，避免重复催领！");
            }
            return new RetentionSmsResult(parcelId, RetentionSupport.offset(prepared.remindTime(), clock),
                    RetentionSupport.offset(sentAt, clock), false, RetentionSmsResult.SmsResultEnum.SENT);
        });
    }
}
