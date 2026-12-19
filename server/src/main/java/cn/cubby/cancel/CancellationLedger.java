package cn.cubby.cancel;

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

/** H 取消记录、超时待处理清单和按下单日统计，按 H-R11、H-R12 限定范围。 */
@Service
class CancellationLedger {
    private final JdbcTemplate db;
    private final Clock clock;

    CancellationLedger(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    private record Page(int number, int size) {
        static Page of(Integer page, Integer size) {
            int number = page == null ? 1 : page;
            int current = size == null ? 20 : size;
            if (number < 1 || current < 1 || current > 100) throw invalidQuery();
            return new Page(number, current);
        }

        long offset() {
            return (number - 1L) * size;
        }
    }

    private static BusinessException invalidQuery() {
        return new BusinessException(400, INVALID_QUERY, "请核对筛选条件和分页参数！");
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
                time(rs, "order_time"), rs.getInt("arrival_limit_hours"), time(rs, "arrival_deadline"),
                rs.getString("estimated_fee"), rs.getObject("tariff_id", Integer.class));
        if (rs.getObject("identity_result") != null)
            order.identityResult(IdentityResultEnum.fromValue(rs.getInt("identity_result")));
        if (rs.getObject("inspection_result") != null)
            order.inspectionResult(InspectionResultEnum.fromValue(rs.getInt("inspection_result")));
        if (rs.getObject("cancel_reason") != null)
            order.cancelReason(CancelReasonEnum.fromValue(rs.getInt("cancel_reason")));
        return order.arrivalTime(time(rs, "arrival_time")).actualWeight(rs.getString("actual_weight"))
                .actualFee(rs.getString("actual_fee")).payTime(time(rs, "pay_time"))
                .waybillNo(rs.getString("waybill_no")).collectTime(time(rs, "collect_time"));
    }

    /** senderId 为空表示工作人员查询本站全部记录，否则只查本人订单。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    SendPage records(LocalDate orderDate, Integer cancelReason, Integer page, Integer pageSize, String senderId) {
        Page p = Page.of(page, pageSize);
        if (cancelReason != null && cancelReason != 0 && cancelReason != 1) throw invalidQuery();
        var where = new StringBuilder(" FROM send_order WHERE order_status=3");
        var args = new ArrayList<Object>();
        if (senderId != null) {
            where.append(" AND sender_id=?");
            args.add(senderId);
        }
        if (orderDate != null) {
            where.append(" AND order_time>=? AND order_time<?");
            args.add(orderDate.atStartOfDay());
            args.add(orderDate.plusDays(1).atStartOfDay());
        }
        if (cancelReason != null) {
            where.append(" AND cancel_reason=?");
            args.add(cancelReason);
        }
        int total = db.queryForObject("SELECT count(*)" + where, Integer.class, args.toArray());
        args.add(p.size());
        args.add(p.offset());
        var items = db.query("SELECT *" + where + " ORDER BY order_time DESC, order_id DESC LIMIT ? OFFSET ?",
                this::map, args.toArray());
        return new SendPage(total, p.number(), p.size(), items);
    }

    /** 只读查询当前仍满足 H-R6 的订单，不改变订单状态。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    SendPage overdue(Integer page, Integer pageSize) {
        Page p = Page.of(page, pageSize);
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        String where = " FROM send_order WHERE order_status=0 AND arrival_time IS NULL AND arrival_deadline<=?";
        int total = db.queryForObject("SELECT count(*)" + where, Integer.class, now);
        var items = db.query("SELECT *" + where + " ORDER BY arrival_deadline ASC, order_id ASC LIMIT ? OFFSET ?",
                this::map, now, p.size(), p.offset());
        return new SendPage(total, p.number(), p.size(), items);
    }

    /** 按上海时间的下单日期归组，分母为该日全部订单，原因筛选和翻页不影响统计。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    SendCancelStats stats(LocalDate orderDate) {
        if (orderDate == null) throw invalidQuery();
        LocalDateTime from = orderDate.atStartOfDay();
        LocalDateTime until = orderDate.plusDays(1).atStartOfDay();
        return db.queryForObject("""
                SELECT count(*) FILTER (WHERE order_status=3),
                       count(*) FILTER (WHERE order_status=3 AND cancel_reason=0),
                       count(*) FILTER (WHERE order_status=3 AND cancel_reason=1),
                       (count(*) FILTER (WHERE order_status=3 AND cancel_reason=1))::numeric
                           / nullif(count(*) FILTER (WHERE order_status=3),0)
                FROM send_order WHERE order_time>=? AND order_time<?
                """, (rs, row) -> new SendCancelStats(rs.getInt(1), rs.getInt(2), rs.getInt(3),
                rs.getBigDecimal(4)), from, until);
    }
}
