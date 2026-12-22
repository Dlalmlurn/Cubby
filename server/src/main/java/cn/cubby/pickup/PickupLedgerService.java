package cn.cubby.pickup;

import cn.cubby.api.model.*;
import cn.cubby.common.BusinessException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static cn.cubby.common.ErrorCode.*;

/** B-R13、B-R14：工作人员出库台账、详情和相关统计；确认丢失件保留在列表中并从统计排除。 */
@Service
public class PickupLedgerService {
    private static final String SOURCE = """
            FROM pickup_record r JOIN parcel p ON p.parcel_id=r.parcel_id
            WHERE true
            """;
    private static final String LOST = """
            EXISTS (SELECT 1 FROM exception_event x WHERE x.parcel_id=r.parcel_id
                    AND x.action='CLOSE' AND x.handling='LOST')
            """;
    private final JdbcTemplate db;
    private final Clock clock;

    public PickupLedgerService(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    private record Stats(int picked, int unknown, int supplement, int self, int proxy, int kiosk, int counter) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PickupLedger list(LocalDate date, String waybillNo, String pickupCode, InboundCarrier carrier,
                             Integer method, Integer relation, int page, int size) {
        if (page < 1 || size < 1 || size > 100
                || method != null && method != 0 && method != 1 && method != 3
                || relation != null && relation != 0 && relation != 1)
            throw invalidQuery();
        String bill = waybillNo == null ? "" : waybillNo.strip();
        String code = pickupCode == null ? "" : pickupCode.strip();
        if (bill.length() > 64 || code.length() > 64) throw invalidQuery();
        var where = new StringBuilder(SOURCE);
        List<Object> args = new ArrayList<>();
        LocalDate day = date == null ? LocalDate.now(clock) : date;
        where.append(" AND r.register_time>=? AND r.register_time<?");
        args.add(day.atStartOfDay());
        args.add(day.plusDays(1).atStartOfDay());
        if (!bill.isEmpty()) { where.append(" AND p.waybill_no=?"); args.add(bill); }
        if (!code.isEmpty()) { where.append(" AND p.pickup_code=?"); args.add(code); }
        if (carrier != null) { where.append(" AND p.carrier_name=?"); args.add(carrier.getValue()); }
        if (method != null) { where.append(" AND r.pickup_method=?"); args.add(method); }
        if (relation != null) { where.append(" AND r.picker_relation=?"); args.add(relation); }

        String filter = where.toString();
        int total = db.queryForObject("SELECT count(*) " + filter, Integer.class, args.toArray());
        var listArgs = new ArrayList<>(args);
        listArgs.add(size);
        listArgs.add((long) (page - 1) * size);
        var items = db.query("SELECT r.pickup_id,r.parcel_id,p.pickup_code,p.carrier_name,p.waybill_no,r.register_time,"
                        + " r.pickup_method,r.picker_relation,r.oper_id,r.picker_id,r.photo_ref, " + LOST + " AS lost "
                        + filter + " ORDER BY r.register_time DESC,r.pickup_id DESC LIMIT ? OFFSET ?",
                this::row, listArgs.toArray());
        Stats stats = db.queryForObject("SELECT"
                + " count(*) FILTER (WHERE NOT " + LOST + ") AS picked,"
                + " count(*) FILTER (WHERE NOT " + LOST + " AND r.picker_relation IS NULL) AS unknown_cnt,"
                + " count(*) FILTER (WHERE NOT " + LOST + " AND r.pickup_method=3) AS supplement,"
                + " count(*) FILTER (WHERE NOT " + LOST + " AND r.picker_relation=0) AS self_cnt,"
                + " count(*) FILTER (WHERE NOT " + LOST + " AND r.picker_relation=1) AS proxy_cnt,"
                + " count(*) FILTER (WHERE NOT " + LOST + " AND r.pickup_method=0) AS kiosk_cnt,"
                + " count(*) FILTER (WHERE NOT " + LOST + " AND r.pickup_method=1) AS counter_cnt "
                + filter, (rs, n) -> new Stats(rs.getInt("picked"), rs.getInt("unknown_cnt"), rs.getInt("supplement"),
                rs.getInt("self_cnt"), rs.getInt("proxy_cnt"), rs.getInt("kiosk_cnt"), rs.getInt("counter_cnt")),
                args.toArray());
        int known = stats.self() + stats.proxy();
        int scanned = stats.kiosk() + stats.counter();
        return new PickupLedger(items, total, stats.picked(), stats.unknown(), stats.supplement(),
                ratio(stats.self(), known), ratio(stats.proxy(), known),
                ratio(stats.kiosk(), scanned), ratio(stats.counter(), scanned), page, size);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PickupRow detail(String parcelId) {
        return db.query("SELECT r.pickup_id,r.parcel_id,p.pickup_code,p.carrier_name,p.waybill_no,r.register_time,"
                        + " r.pickup_method,r.picker_relation,r.oper_id,r.picker_id,r.photo_ref, " + LOST + " AS lost "
                        + SOURCE + " AND r.parcel_id=?", this::row, parcelId)
                .stream().findFirst()
                .orElseThrow(() -> new BusinessException(404, PICKUP_NOT_FOUND, "无法查看该出库记录！"));
    }

    private static BusinessException invalidQuery() {
        return new BusinessException(400, INVALID_QUERY, "请核对筛选条件和分页参数！");
    }

    private static BigDecimal ratio(int part, int whole) {
        return whole == 0 ? null : BigDecimal.valueOf(part).divide(BigDecimal.valueOf(whole), 4, RoundingMode.HALF_UP);
    }

    private PickupRow row(ResultSet rs, int n) throws SQLException {
        var row = new PickupRow(rs.getString("parcel_id"), rs.getLong("pickup_id"), rs.getString("pickup_code"),
                InboundCarrier.fromValue(rs.getString("carrier_name")), rs.getString("waybill_no"),
                time(rs.getObject("register_time", LocalDateTime.class)),
                PickupRow.MethodEnum.fromValue(rs.getInt("pickup_method")), rs.getBoolean("lost"));
        Integer relation = rs.getObject("picker_relation", Integer.class);
        if (relation != null) row.relation(PickupRow.RelationEnum.fromValue(relation));
        return row.operId(rs.getString("oper_id")).pickerId(rs.getString("picker_id")).photoRef(rs.getString("photo_ref"));
    }

    private OffsetDateTime time(LocalDateTime value) {
        return value == null ? null : value.atZone(clock.getZone()).toOffsetDateTime();
    }
}
