package cn.cubby.cancel;

import cn.cubby.account.BusinessNotices;
import cn.cubby.common.JobSchedule;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** H02 每轮固定时刻筛查到期未到站的待寄出订单，逐单提交状态、App 消息和短信。 */
@Service
class TimeoutCancellation {
    private static final Logger log = LoggerFactory.getLogger(TimeoutCancellation.class);

    record Summary(int cancelled, int skipped, int failed) {}

    private record Candidate(String orderId, LocalDateTime deadline) {}

    private record Locked(int status, LocalDateTime arrivalTime, LocalDateTime deadline) {}

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final BusinessNotices notices;
    private final int batchSize;

    TimeoutCancellation(JdbcTemplate db, TransactionTemplate tx, Clock clock, BusinessNotices notices,
                        @Value("${cubby.send.timeout-batch-size:100}") int batchSize) {
        if (batchSize <= 0) throw new IllegalArgumentException("超时取消批量须为正整数");
        this.db = db;
        this.tx = tx;
        this.clock = clock;
        this.notices = notices;
        this.batchSize = batchSize;
    }

    @EventListener
    public void onTimeoutScan(JobSchedule.OrderTimeoutScan event) {
        scan();
    }

    Summary scan() {
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        int cancelled = 0;
        int skipped = 0;
        int failed = 0;
        LocalDateTime afterDeadline = null;
        String afterId = null;
        while (true) {
            List<Candidate> batch = candidates(now, afterDeadline, afterId);
            if (batch.isEmpty()) break;
            for (Candidate candidate : batch) {
                try {
                    boolean done = Boolean.TRUE.equals(tx.execute(status -> cancelOne(candidate.orderId(), now)));
                    if (done) cancelled++;
                    else skipped++;
                } catch (RuntimeException failure) {
                    failed++;
                    log.warn("超时取消订单 {} 失败，异常类型 {}", candidate.orderId(), failure.getClass().getSimpleName());
                }
            }
            Candidate last = batch.getLast();
            afterDeadline = last.deadline();
            afterId = last.orderId();
        }
        log.info("超时取消本轮完成，取消 {} 单，跳过 {} 单，失败 {} 单", cancelled, skipped, failed);
        return new Summary(cancelled, skipped, failed);
    }

    private List<Candidate> candidates(LocalDateTime now, LocalDateTime afterDeadline, String afterId) {
        if (afterDeadline == null) {
            return db.query("""
                    SELECT order_id,arrival_deadline FROM send_order
                    WHERE order_status=0 AND arrival_time IS NULL AND arrival_deadline<=?
                    ORDER BY arrival_deadline ASC, order_id ASC LIMIT ?
                    """, (rs, row) -> new Candidate(rs.getString(1),
                    rs.getObject(2, LocalDateTime.class)), now, batchSize);
        }
        return db.query("""
                SELECT order_id,arrival_deadline FROM send_order
                WHERE order_status=0 AND arrival_time IS NULL AND arrival_deadline<=?
                  AND (arrival_deadline>? OR (arrival_deadline=? AND order_id>?))
                ORDER BY arrival_deadline ASC, order_id ASC LIMIT ?
                """, (rs, row) -> new Candidate(rs.getString(1),
                rs.getObject(2, LocalDateTime.class)), now, afterDeadline, afterDeadline, afterId, batchSize);
    }

    private boolean cancelOne(String orderId, LocalDateTime now) {
        var rows = db.query("""
                SELECT order_status,arrival_time,arrival_deadline FROM send_order WHERE order_id=? FOR UPDATE
                """, (rs, row) -> new Locked(rs.getInt(1), rs.getObject(2, LocalDateTime.class),
                rs.getObject(3, LocalDateTime.class)), orderId);
        if (rows.isEmpty()) return false;
        Locked order = rows.getFirst();
        if (order.status() != 0 || order.arrivalTime() != null || order.deadline().isAfter(now)) return false;
        int updated = db.update("""
                UPDATE send_order SET order_status=3,cancel_reason=1
                WHERE order_id=? AND order_status=0 AND arrival_time IS NULL AND arrival_deadline<=?
                """, orderId, now);
        if (updated == 0) return false;
        notices.order(orderId, BusinessNotices.OrderEvent.SEND_TIMEOUT_CANCELLED);
        return true;
    }
}
