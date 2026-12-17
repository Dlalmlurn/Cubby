package cn.cubby.sendhandle;

import cn.cubby.api.model.*;
import cn.cubby.common.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static cn.cubby.api.model.SendOrder.*;
import static cn.cubby.common.ErrorCode.*;

@Service
class SendLedger {
    private final JdbcTemplate db;
    private final Clock clock;

    SendLedger(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    OffsetDateTime now() {
        return OffsetDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
    }

    private OffsetDateTime time(ResultSet rs, String field) throws SQLException {
        var local = rs.getObject(field, LocalDateTime.class);
        return local == null ? null : local.atZone(clock.getZone()).toOffsetDateTime();
    }

    private SendOrder map(ResultSet rs, int row) throws SQLException {
        var order = new SendOrder(rs.getString("order_id"), InboundCarrier.fromValue(rs.getString("carrier_name")),
                ItemTypeEnum.fromValue(rs.getString("item_type")), rs.getString("sender_name"),
                rs.getString("sender_mobile"), rs.getString("receiver_name"), rs.getString("receiver_mobile"),
                rs.getString("receiver_address"), rs.getString("send_code"), OrderStatusEnum.fromValue(rs.getInt("order_status")),
                time(rs,"order_time"), rs.getInt("arrival_limit_hours"), time(rs,"arrival_deadline"),
                rs.getString("estimated_fee"), rs.getObject("tariff_id", Integer.class));
        if (rs.getObject("identity_result") != null)
            order.identityResult(IdentityResultEnum.fromValue(rs.getInt("identity_result")));
        if (rs.getObject("inspection_result") != null)
            order.inspectionResult(InspectionResultEnum.fromValue(rs.getInt("inspection_result")));
        if (rs.getObject("cancel_reason") != null)
            order.cancelReason(CancelReasonEnum.fromValue(rs.getInt("cancel_reason")));
        return order.arrivalTime(time(rs,"arrival_time")).actualWeight(rs.getString("actual_weight"))
                .actualFee(rs.getString("actual_fee")).payTime(time(rs,"pay_time"))
                .waybillNo(rs.getString("waybill_no")).collectTime(time(rs,"collect_time"));
    }

    SendOrder scan(String code) {
        return db.query("SELECT * FROM send_order WHERE send_code=? FOR UPDATE", this::map, code)
                .stream().findFirst().orElseThrow(() ->
                        new BusinessException(404, SEND_CODE_NOT_FOUND, "未找到订单，请核对寄件码！"));
    }

    SendOrder lock(String id) {
        return db.query("SELECT * FROM send_order WHERE order_id=? FOR UPDATE", this::map, id)
                .stream().findFirst().orElseThrow(SendLedger::inaccessible);
    }

    SendOrder mine(String id, String user, boolean lock) {
        return db.query("SELECT * FROM send_order WHERE order_id=? AND sender_id=?" + (lock ? " FOR UPDATE" : ""),
                this::map, id, user).stream().findFirst().orElseThrow(SendLedger::inaccessible);
    }

    void notice(String id, String event, String title, String content, OffsetDateTime time) {
        String key = event + ":" + id;
        int inserted = db.update("""
                INSERT INTO notice_message(event_key,recipient_id,order_id,title,content,created_time)
                SELECT ?,sender_id,order_id,?,?,? FROM send_order WHERE order_id=?
                ON CONFLICT (event_key) DO NOTHING
                """, key, title, content, time.toLocalDateTime(), id);
        if (inserted == 0 && db.queryForList("""
                SELECT message_id FROM notice_message n JOIN send_order s USING (order_id)
                WHERE n.event_key=? AND s.order_id=? AND n.recipient_id=s.sender_id
                """, key, id).isEmpty()) throw new BusinessException(500, SUBMIT_FAILED, "提交失败，请重试！");
    }

    private static BusinessException inaccessible() {
        return new BusinessException(404, ORDER_INACCESSIBLE, "无法访问该订单！");
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SendPage list(Integer status, InboundCarrier carrier, String keyword, LocalDate day, int page, int size) {
        var where = new StringBuilder(" FROM send_order WHERE true");
        var args = new ArrayList<>();
        if (status != null) {
            if (status < 0 || status > 4) throw new BusinessException(400, INVALID_QUERY, "请核对筛选条件和分页参数！");
            where.append(" AND order_status=?");
            args.add(status);
        }
        if (carrier != null) {
            where.append(" AND carrier_name=?");
            args.add(carrier.getValue());
        }
        if (keyword != null && !keyword.isEmpty()) {
            where.append(" AND (strpos(send_code,?)>0 OR strpos(waybill_no,?)>0 OR strpos(sender_name,?)>0)");
            for (int i = 0; i < 3; i++) args.add(keyword);
        }
        if (day != null) {
            where.append(" AND collect_time>=? AND collect_time<?");
            args.add(day.atStartOfDay());
            args.add(day.plusDays(1).atStartOfDay());
        }
        int total = db.queryForObject("SELECT count(*)" + where, Integer.class, args.toArray());
        String sort = day != null || Integer.valueOf(2).equals(status) ? "collect_time" : "order_time";
        args.add(size);
        args.add((long)(page - 1) * size);
        var items = db.query("SELECT *" + where + " ORDER BY " + sort + " DESC, order_id DESC LIMIT ? OFFSET ?",
                this::map, args.toArray());
        return new SendPage(total, page, size, items);
    }

    SendDaily daily(LocalDate date) {
        var from = date.atStartOfDay();
        var until = from.plusDays(1);
        return db.queryForObject("""
                WITH arrivals AS (
                    SELECT count(*) arrived, count(*) FILTER (WHERE order_status=4) rejected
                    FROM send_order WHERE arrival_time>=? AND arrival_time<?
                ), payments AS (
                    SELECT count(*) paid, coalesce(sum(actual_fee),0.00) income,
                        count(*) FILTER (WHERE collect_time<=pay_time+interval '24 hours') timely
                    FROM send_order WHERE order_status IN (1,2) AND pay_time>=? AND pay_time<?
                )
                SELECT arrived, income, rejected::numeric/nullif(arrived,0), timely::numeric/nullif(paid,0)
                FROM arrivals CROSS JOIN payments
                """, (rs, row) -> new SendDaily(rs.getInt(1), rs.getString(2), rs.getBigDecimal(3),
                rs.getBigDecimal(4)), from, until, from, until);
    }
}
