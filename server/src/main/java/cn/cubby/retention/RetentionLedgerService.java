package cn.cubby.retention;

import cn.cubby.api.model.InboundCarrier;
import cn.cubby.api.model.RetentionLedger;
import cn.cubby.api.model.RetentionRow;
import cn.cubby.common.BusinessException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static cn.cubby.common.ErrorCode.INVALID_QUERY;

/** C01/C02 台账、统计与导出。筛选范围先按原货架和入库日期限定，类别只影响清单。 */
@Service
class RetentionLedgerService {
    private static final String BLOCKED = """
            (COALESCE(p.exception_status,-1) IN (0,1) OR EXISTS (SELECT 1 FROM refusal_request r
              WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL))""";
    private static final String SENT = """
            EXISTS (SELECT 1 FROM retention_sms s WHERE s.parcel_id=p.parcel_id AND s.sent_time IS NOT NULL)""";
    private static final Set<String> CATEGORIES = Set.of("ALL_IN_STOCK", "RETENTION", "OVERDUE", "NOT_SENT", "SENT",
            "UNSHELVED_OVERDUE", "ON_SHELF_OVERDUE", "MOVED");

    private final JdbcTemplate db;
    private final Clock clock;

    RetentionLedgerService(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    private record Filter(String category, String shelfNo, LocalDate inboundDate) {
    }

    private static BusinessException invalid() {
        return new BusinessException(400, INVALID_QUERY, "请核对筛选条件和分页参数！");
    }

    private Filter parse(String category, String shelfNo, LocalDate inboundDate) {
        String value = category == null ? "ALL_IN_STOCK" : category;
        if (!CATEGORIES.contains(value)) throw invalid();
        if (shelfNo != null && (shelfNo.isEmpty() || shelfNo.length() > 20 || shelfNo.indexOf('-') >= 0
                || !shelfNo.equals(shelfNo.strip()))) throw invalid();
        return new Filter(value, shelfNo, inboundDate);
    }

    private String baseWhere(Filter filter, List<Object> args) {
        var sql = new StringBuilder(" WHERE p.parcel_status=0");
        if (filter.shelfNo() != null) {
            sql.append(" AND p.shelf_no=?");
            args.add(filter.shelfNo());
        }
        if (filter.inboundDate() != null) {
            sql.append(" AND p.inbound_time>=? AND p.inbound_time<?");
            args.add(filter.inboundDate().atStartOfDay());
            args.add(filter.inboundDate().plusDays(1).atStartOfDay());
        }
        return sql.toString();
    }

    private String categoryWhere(String category, LocalDateTime now, List<Object> args) {
        String retention = "p.shelved_time IS NOT NULL AND p.remind_time<=? AND p.expire_time>=? AND NOT " + BLOCKED;
        return switch (category) {
            case "ALL_IN_STOCK" -> "";
            case "RETENTION" -> {
                args.add(now);
                args.add(now);
                yield " AND (" + retention + ")";
            }
            case "NOT_SENT" -> {
                args.add(now);
                args.add(now);
                yield " AND (" + retention + " AND NOT " + SENT + ")";
            }
            case "SENT" -> {
                args.add(now);
                args.add(now);
                yield " AND (" + retention + " AND " + SENT + ")";
            }
            case "OVERDUE" -> {
                args.add(now);
                yield " AND (p.expire_time<? AND NOT " + BLOCKED + ")";
            }
            case "UNSHELVED_OVERDUE" -> {
                args.add(now);
                yield " AND (p.expire_time<? AND NOT " + BLOCKED + " AND p.shelved_time IS NULL)";
            }
            case "ON_SHELF_OVERDUE" -> {
                args.add(now);
                yield " AND (p.expire_time<? AND NOT " + BLOCKED
                        + " AND p.shelved_time IS NOT NULL AND p.is_occupying)";
            }
            case "MOVED" -> {
                args.add(now);
                yield " AND (p.expire_time<? AND NOT " + BLOCKED
                        + " AND p.shelved_time IS NOT NULL AND NOT p.is_occupying)";
            }
            default -> throw invalid();
        };
    }

    private String rowSql(Filter filter, LocalDateTime now, List<Object> args) {
        var base = new ArrayList<Object>();
        String baseWhere = baseWhere(filter, base);
        var category = new ArrayList<Object>();
        String categoryWhere = categoryWhere(filter.category(), now, category);
        args.addAll(base);
        args.addAll(category);
        return """
                SELECT p.parcel_id,p.waybill_no,p.carrier_name,p.pickup_code,p.shelf_no,p.layer_no,p.is_occupying,
                       p.shelved_time,right(p.recipient_mobile,4) AS recipient_tail,p.remind_time,p.expire_time,
                       s.first_attempt_time,s.sent_time
                FROM parcel p LEFT JOIN retention_sms s ON s.parcel_id=p.parcel_id
                """ + baseWhere + categoryWhere + " ORDER BY p.expire_time DESC,p.parcel_id DESC";
    }

    private RetentionRow row(ResultSet rs) throws SQLException {
        String shelfNo = rs.getString("shelf_no");
        int layerNo = rs.getInt("layer_no");
        LocalDateTime shelved = rs.getObject("shelved_time", LocalDateTime.class);
        boolean occupied = rs.getBoolean("is_occupying");
        LocalDateTime sent = rs.getObject("sent_time", LocalDateTime.class);
        boolean attempted = rs.getObject("first_attempt_time", LocalDateTime.class) != null;
        var reminder = sent != null ? RetentionRow.ReminderEnum.SENT
                : attempted ? RetentionRow.ReminderEnum.NOT_SENT : RetentionRow.ReminderEnum.NOT_ATTEMPTED;
        var row = new RetentionRow(rs.getString("parcel_id"), rs.getString("waybill_no"),
                InboundCarrier.fromValue(rs.getString("carrier_name")), rs.getString("pickup_code"), shelfNo, layerNo,
                RetentionSupport.location(shelfNo, layerNo, shelved, occupied), occupied,
                rs.getString("recipient_tail"),
                RetentionSupport.offset(rs.getObject("remind_time", LocalDateTime.class), clock),
                RetentionSupport.offset(rs.getObject("expire_time", LocalDateTime.class), clock), reminder);
        if (sent != null) row.sentTime(RetentionSupport.offset(sent, clock));
        return row;
    }

    private int[] stats(Filter filter, LocalDateTime now) {
        var args = new ArrayList<Object>();
        for (int i = 0; i < 7; i++) args.add(now);
        String base = baseWhere(filter, args);
        String sql = "SELECT "
                + "count(*) FILTER (WHERE p.shelved_time IS NOT NULL AND p.remind_time<=? AND p.expire_time>=? AND NOT "
                + BLOCKED + " AND NOT " + SENT + ") AS pending, "
                + "count(*) FILTER (WHERE p.shelved_time IS NOT NULL AND p.remind_time<=? AND p.expire_time>=? AND NOT "
                + BLOCKED + " AND " + SENT + ") AS reminded, "
                + "count(*) FILTER (WHERE p.expire_time<? AND NOT " + BLOCKED
                + " AND p.shelved_time IS NOT NULL AND p.is_occupying) AS on_shelf, "
                + "count(*) FILTER (WHERE p.expire_time<? AND NOT " + BLOCKED
                + " AND p.shelved_time IS NOT NULL AND NOT p.is_occupying) AS moved, "
                + "count(*) FILTER (WHERE p.expire_time<? AND NOT " + BLOCKED
                + " AND p.shelved_time IS NULL) AS unshelved "
                + "FROM parcel p" + base;
        return db.queryForObject(sql, (rs, n) -> new int[]{rs.getInt("pending"), rs.getInt("reminded"),
                rs.getInt("on_shelf"), rs.getInt("moved"), rs.getInt("unshelved")}, args.toArray());
    }

    private int todaySupplemented(Filter filter, LocalDateTime start, LocalDateTime end) {
        var args = new ArrayList<Object>();
        args.add(start);
        args.add(end);
        var sql = new StringBuilder("""
                SELECT count(*) FROM pickup_record r JOIN parcel p USING(parcel_id)
                WHERE r.pickup_method=3 AND r.register_time>=? AND r.register_time<?
                  AND NOT EXISTS (SELECT 1 FROM exception_event x
                    WHERE x.parcel_id=r.parcel_id AND x.action='CLOSE' AND x.handling='LOST')
                """);
        if (filter.shelfNo() != null) {
            sql.append(" AND p.shelf_no=?");
            args.add(filter.shelfNo());
        }
        if (filter.inboundDate() != null) {
            sql.append(" AND p.inbound_time>=? AND p.inbound_time<?");
            args.add(filter.inboundDate().atStartOfDay());
            args.add(filter.inboundDate().plusDays(1).atStartOfDay());
        }
        return db.queryForObject(sql.toString(), Integer.class, args.toArray());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    RetentionLedger list(String category, String shelfNo, LocalDate inboundDate, Integer page, Integer pageSize) {
        int number = page == null ? 1 : page;
        int size = pageSize == null ? 20 : pageSize;
        if (number < 1 || size < 1 || size > 100) throw invalid();
        Filter filter = parse(category, shelfNo, inboundDate);
        LocalDateTime now = RetentionSupport.now(clock);
        LocalDate today = LocalDate.now(clock);
        var countArgs = new ArrayList<Object>();
        String where = baseWhere(filter, countArgs) + categoryWhere(filter.category(), now, countArgs);
        int total = db.queryForObject("SELECT count(*) FROM parcel p" + where, Integer.class, countArgs.toArray());
        var args = new ArrayList<Object>();
        String sql = rowSql(filter, now, args);
        args.add(size);
        args.add((long) (number - 1) * size);
        List<RetentionRow> items = db.query(sql + " LIMIT ? OFFSET ?", (rs, n) -> row(rs), args.toArray());
        int[] stats = stats(filter, now);
        int supplemented = todaySupplemented(filter, today.atStartOfDay(), today.plusDays(1).atStartOfDay());
        return new RetentionLedger(items, total, stats[0], stats[1], stats[2], stats[3], supplemented,
                number, size, stats[4]);
    }

    private static String reminderText(RetentionRow.ReminderEnum reminder) {
        return switch (reminder) {
            case NOT_ATTEMPTED -> "未尝试";
            case NOT_SENT -> "未发送";
            case SENT -> "已发送";
        };
    }

    private static String csv(String value) {
        String text = value == null ? "" : value;
        if (text.stripLeading().matches("(?s)^[=+@-].*")) text = "'" + text;
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    ByteArrayResource export(String category, String shelfNo, LocalDate inboundDate) {
        Filter filter = parse(category, shelfNo, inboundDate);
        LocalDateTime now = RetentionSupport.now(clock);
        var args = new ArrayList<Object>();
        String sql = rowSql(filter, now, args);
        var text = new StringBuilder("\ufeff包裹编号,运单号,取件码,收件手机号尾号,当前位置,提醒时点,催领情况,截止时间\r\n");
        db.query(sql, rs -> {
            RetentionRow row = row(rs);
            text.append(csv(row.getParcelId())).append(',')
                    .append(csv(row.getWaybillNo())).append(',')
                    .append(csv(row.getPickupCode())).append(',')
                    .append(csv(row.getRecipientTail())).append(',')
                    .append(csv(row.getLocation())).append(',')
                    .append(csv(RetentionSupport.csvTime(row.getRemindTime()))).append(',')
                    .append(csv(reminderText(row.getReminder()))).append(',')
                    .append(csv(RetentionSupport.csvTime(row.getExpireTime()))).append("\r\n");
        }, args.toArray());
        return new ByteArrayResource(text.toString().getBytes(StandardCharsets.UTF_8));
    }
}
