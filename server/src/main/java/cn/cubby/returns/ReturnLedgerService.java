package cn.cubby.returns;

import cn.cubby.api.model.InboundCarrier;
import cn.cubby.api.model.ReturnLedger;
import cn.cubby.api.model.ReturnRow;
import cn.cubby.common.BusinessException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static cn.cubby.common.ErrorCode.*;

/** I01/I02 台账、详情、统计与导出：待交接按申请或截止时间，已退回按实际交接时间。 */
@Service
public class ReturnLedgerService {
    private static final java.time.format.DateTimeFormatter TIME = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String ACTIVE = """
            EXISTS (SELECT 1 FROM refusal_request r WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL)""";
    private static final String REASON = "(CASE WHEN p.parcel_status=3 THEN p.return_reason WHEN " + ACTIVE
            + " THEN 1 ELSE 0 END)";
    private static final String PENDING = """
            (p.parcel_status=0 AND COALESCE(p.exception_status,-1) NOT IN (0,1)
             AND (""" + ACTIVE + " OR p.expire_time<?))";
    private static final String ORDER = """
            (CASE WHEN p.parcel_status=3 THEN p.return_time
                  ELSE COALESCE((SELECT r.requested_time FROM refusal_request r
                                 WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL), p.expire_time)
             END)""";
    private static final String ROW = """
            SELECT p.parcel_id,p.pickup_code,p.carrier_name,p.waybill_no,p.shelf_no,p.layer_no,p.is_occupying,
                   p.parcel_status,p.exception_status,p.shelved_time,p.expire_time,p.return_reason,p.return_time,
                   right(p.recipient_mobile,4) AS recipient_tail,
            """ + REASON + """
                   AS reason_code,
                   (SELECT r.request_id FROM refusal_request r WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL) AS request_id,
                   (SELECT r.requested_time FROM refusal_request r WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL) AS requested_time,
                   (SELECT r.request_source FROM refusal_request r WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL) AS request_source
            FROM parcel p""";

    private final JdbcTemplate db;
    private final Clock clock;

    public ReturnLedgerService(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    private record Spec(String where, List<Object> args, LocalDateTime now) {}

    private record Stats(int pending, int returned, int overdue, int refusal, BigDecimal seconds) {}

    private static BusinessException invalid() {
        return new BusinessException(400, INVALID_QUERY, "请核对筛选条件和分页参数！");
    }

    private Spec spec(String status, InboundCarrier carrier, String waybill, Integer reason, LocalDate returnDate) {
        String state = status == null ? "" : status;
        if (!state.isEmpty() && !state.equals("PENDING") && !state.equals("RETURNED")) throw invalid();
        if (reason != null && reason != 0 && reason != 1) throw invalid();
        String bill = waybill == null ? "" : waybill.strip();
        if (bill.length() > 80) throw invalid();
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        var args = new ArrayList<Object>();
        var where = new StringBuilder(" WHERE p.parcel_status IN (0,3)");
        if (state.equals("PENDING")) {
            where.append(" AND ").append(PENDING);
            args.add(now);
        } else if (state.equals("RETURNED")) {
            where.append(" AND p.parcel_status=3");
        } else {
            where.append(" AND (p.parcel_status=3 OR ").append(PENDING).append(")");
            args.add(now);
        }
        if (!bill.isEmpty()) {
            where.append(" AND p.waybill_no=?");
            args.add(bill);
        }
        if (carrier != null) {
            where.append(" AND p.carrier_name=?");
            args.add(carrier.getValue());
        }
        if (reason != null) {
            where.append(" AND ").append(REASON).append("=?");
            args.add(reason);
        }
        if (returnDate != null) {
            where.append(" AND p.return_time>=? AND p.return_time<?");
            args.add(returnDate.atStartOfDay());
            args.add(returnDate.plusDays(1).atStartOfDay());
        }
        return new Spec(where.toString(), args, now);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ReturnLedger list(String status, InboundCarrier carrier, String waybill, Integer reason,
                             LocalDate returnDate, int page, int size) {
        if (page < 1 || size < 1 || size > 100) throw invalid();
        Spec spec = spec(status, carrier, waybill, reason, returnDate);
        int total = db.queryForObject("SELECT count(*) FROM parcel p" + spec.where(), Integer.class,
                spec.args().toArray());
        var args = new ArrayList<>(spec.args());
        args.add(size);
        args.add((long) (page - 1) * size);
        List<ReturnRow> items = db.query(ROW + spec.where() + " ORDER BY " + ORDER + " DESC,p.parcel_id DESC LIMIT ? OFFSET ?",
                this::row, args.toArray());
        Stats stats = db.queryForObject("SELECT "
                + "count(*) FILTER (WHERE p.parcel_status=0 AND COALESCE(p.exception_status,-1) NOT IN (0,1)"
                + " AND (" + ACTIVE + " OR p.expire_time<?)) AS pending,"
                + " count(*) FILTER (WHERE p.parcel_status=3) AS returned,"
                + " count(*) FILTER (WHERE p.parcel_status=3 AND p.return_reason=0) AS overdue,"
                + " count(*) FILTER (WHERE p.parcel_status=3 AND p.return_reason=1) AS refusal,"
                + " COALESCE(SUM(CASE WHEN p.parcel_status=3 AND p.return_reason=0"
                + " THEN EXTRACT(EPOCH FROM (p.return_time - p.expire_time))"
                + " WHEN p.parcel_status=3 AND p.return_reason=1"
                + " THEN EXTRACT(EPOCH FROM (p.return_time - (SELECT r.requested_time FROM refusal_request r"
                + " WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL))) END),0) AS seconds"
                + " FROM parcel p" + spec.where(),
                (rs, n) -> new Stats(rs.getInt("pending"), rs.getInt("returned"), rs.getInt("overdue"),
                        rs.getInt("refusal"), rs.getBigDecimal("seconds")),
                join(spec.now(), spec.args()));
        var byCarrier = new LinkedHashMap<String, Integer>();
        db.query("SELECT p.carrier_name,count(*) AS n FROM parcel p" + spec.where()
                        + " GROUP BY p.carrier_name ORDER BY p.carrier_name",
                rs -> { byCarrier.put(rs.getString("carrier_name"), rs.getInt("n")); }, spec.args().toArray());
        return new ReturnLedger(items, total, stats.pending(), stats.returned(),
                ratio(stats.overdue(), stats.returned()), ratio(stats.refusal(), stats.returned()),
                mean(stats.seconds(), stats.returned()), byCarrier, page, size);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ReturnRow detail(String parcelId) {
        return db.query(ROW + " WHERE p.parcel_id=? AND p.parcel_status IN (0,3)", this::row, parcelId)
                .stream().findFirst()
                .orElseThrow(() -> new BusinessException(404, RETURN_NOT_FOUND, "未找到可办理的包裹，请核对包裹编号！"));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public byte[] export(String status, InboundCarrier carrier, String waybill, Integer reason, LocalDate returnDate) {
        Spec spec = spec(status, carrier, waybill, reason, returnDate);
        var text = new StringBuilder("\ufeff包裹编号,状态,退件原因,快递公司,运单号,取件码,货架号,层号,当前位置,占用,"
                + "收件手机号尾号,申请编号,申请时间,申请来源,保管截止时间,实际交接时间\r\n");
        db.query(ROW + spec.where() + " ORDER BY " + ORDER + " DESC,p.parcel_id DESC", rs -> {
            ReturnRow row = row(rs, 0);
            text.append(csv(row.getParcelId())).append(',')
                    .append(csv(statusText(row.getStatus()))).append(',')
                    .append(csv(reasonText(row.getReason()))).append(',')
                    .append(csv(row.getCarrierName() == null ? null : row.getCarrierName().getValue())).append(',')
                    .append(csv(row.getWaybillNo())).append(',')
                    .append(csv(row.getPickupCode())).append(',')
                    .append(csv(row.getShelfNo())).append(',')
                    .append(csv(String.valueOf(row.getLayerNo()))).append(',')
                    .append(csv(row.getLocation())).append(',')
                    .append(csv(Boolean.TRUE.equals(row.getOccupied()) ? "是" : "否")).append(',')
                    .append(csv(row.getRecipientTail())).append(',')
                    .append(csv(row.getRequestId() == null ? "" : String.valueOf(row.getRequestId()))).append(',')
                    .append(csv(csvTime(row.getRequestedTime()))).append(',')
                    .append(csv(sourceText(row.getSource()))).append(',')
                    .append(csv(csvTime(row.getExpireTime()))).append(',')
                    .append(csv(csvTime(row.getReturnTime()))).append("\r\n");
        }, spec.args().toArray());
        return text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static Object[] join(LocalDateTime now, List<Object> args) {
        var all = new ArrayList<Object>();
        all.add(now);
        all.addAll(args);
        return all.toArray();
    }

    private static BigDecimal ratio(int part, int whole) {
        return whole == 0 ? null : BigDecimal.valueOf(part).divide(BigDecimal.valueOf(whole), 4, RoundingMode.HALF_UP);
    }

    private static BigDecimal mean(BigDecimal seconds, int returned) {
        return returned == 0 ? null : seconds.divide(BigDecimal.valueOf(returned), 2, RoundingMode.HALF_UP);
    }

    private static String statusText(ReturnRow.StatusEnum status) {
        if (status == null) return "";
        return switch (status) {
            case PENDING -> "待交接";
            case INVESTIGATING -> "调查中";
            case RETURNED -> "已退回";
        };
    }

    private static String reasonText(ReturnRow.ReasonEnum reason) {
        if (reason == null) return "";
        return reason == ReturnRow.ReasonEnum.NUMBER_0 ? "超期" : "拒收";
    }

    private static String sourceText(ReturnRow.SourceEnum source) {
        if (source == null) return "";
        return source == ReturnRow.SourceEnum.NUMBER_0 ? "本人申请" : "工作人员代办";
    }

    private static String csvTime(OffsetDateTime value) {
        return value == null ? "" : TIME.format(value.toLocalDateTime());
    }

    private static String csv(String value) {
        String text = value == null ? "" : value;
        if (text.stripLeading().matches("(?s)^[=+@-].*")) text = "'" + text;
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }

    private ReturnRow row(ResultSet rs, int n) throws SQLException {
        String shelf = rs.getString("shelf_no");
        int layer = rs.getInt("layer_no");
        LocalDateTime shelved = rs.getObject("shelved_time", LocalDateTime.class);
        boolean occupied = rs.getBoolean("is_occupying");
        int state = rs.getInt("parcel_status");
        boolean returned = state == 3;
        Integer exception = rs.getObject("exception_status", Integer.class);
        String status = returned ? "RETURNED" : exception != null && exception <= 1 ? "INVESTIGATING" : "PENDING";
        String location = returned ? "已退回"
                : shelved == null ? "待上架" : occupied ? shelf + " 号货架第 " + layer + " 层" : "超期区";
        var row = new ReturnRow(rs.getString("parcel_id"), rs.getString("pickup_code"),
                InboundCarrier.fromValue(rs.getString("carrier_name")), rs.getString("waybill_no"), shelf, layer,
                ReturnRow.ReasonEnum.fromValue(rs.getInt("reason_code")), ReturnRow.StatusEnum.fromValue(status),
                offset(rs.getObject("expire_time", LocalDateTime.class)), occupied)
                .location(location).recipientTail(rs.getString("recipient_tail"));
        LocalDateTime returnTime = rs.getObject("return_time", LocalDateTime.class);
        if (returnTime != null) row.returnTime(offset(returnTime));
        LocalDateTime requested = rs.getObject("requested_time", LocalDateTime.class);
        if (requested != null) row.requestedTime(offset(requested));
        Long requestId = rs.getObject("request_id", Long.class);
        if (requestId != null) row.requestId(requestId);
        Integer source = rs.getObject("request_source", Integer.class);
        if (source != null) row.source(ReturnRow.SourceEnum.fromValue(source));
        return row;
    }

    private OffsetDateTime offset(LocalDateTime value) {
        return value == null ? null : value.atZone(clock.getZone()).toOffsetDateTime();
    }
}
