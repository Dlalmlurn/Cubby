package cn.cubby.inbound;

import cn.cubby.api.model.*;
import cn.cubby.common.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static cn.cubby.common.ErrorCode.*;

@Service
public class ParcelLedger {
    // 照片独立聚合，避免一件多图放大台账件数。
    private static final String SELECT = """
            SELECT p.*, ARRAY(SELECT photo_ref FROM inbound_photo i WHERE i.parcel_id=p.parcel_id
                                ORDER BY photo_id) AS refs FROM parcel p
            """;
    private final JdbcTemplate db;
    private final Clock clock;

    public ParcelLedger(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    OffsetDateTime time(LocalDateTime value) {
        return value == null ? null : value.atZone(clock.getZone()).toOffsetDateTime();
    }

    private OffsetDateTime date(ResultSet rs, String column) throws SQLException {
        return time(rs.getObject(column, LocalDateTime.class));
    }

    private InboundParcel parcel(ResultSet rs, int index) throws SQLException {
        return new InboundParcel(rs.getString("parcel_id"), rs.getString("carrier_name"), rs.getString("waybill_no"),
                rs.getString("recipient_mobile"), rs.getString("shelf_no"), rs.getInt("layer_no"),
                InboundParcel.PackagingStatusEnum.fromValue(rs.getInt("packaging_status")), rs.getString("pickup_code"),
                InboundParcel.ParcelStatusEnum.fromValue(rs.getInt("parcel_status")), rs.getString("inbound_oper_id"),
                rs.getString("recipient_id"), Arrays.asList((String[]) rs.getArray("refs").getArray()),
                date(rs,"inbound_time"), rs.getInt("keep_hours"), date(rs,"expire_time"), date(rs,"remind_time"),
                date(rs,"shelved_time"), rs.getBoolean("is_occupying"));
    }

    InboundParcel latest(String carrier, String waybill) {
        // 同秒再次到件优先当前有效记录，退回历史再按交接时间排序。
        return db.query(SELECT + """
                WHERE carrier_name=? AND waybill_no=?
                ORDER BY (parcel_status<>3) DESC, inbound_time DESC, return_time DESC, parcel_id DESC LIMIT 1
                """, this::parcel, carrier, waybill).stream().findFirst().orElse(null);
    }

    InboundParcel find(String id, boolean lock) {
        return db.query(SELECT + "WHERE parcel_id=?" + (lock ? " FOR UPDATE OF p" : ""), this::parcel, id)
                .stream().findFirst().orElseThrow(() -> new BusinessException(404, PARCEL_NOT_FOUND, "未找到在库包裹，请核对包裹编号！"));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public InboundLedger list(String keyword, LocalDate day, InboundCarrier carrier, int page, int size,
                              boolean pending, String pickupCode) {
        var where = new StringBuilder(" WHERE true");
        List<Object> args = new ArrayList<>();
        if (keyword != null) {
            where.append(" AND strpos(waybill_no,?)>0");
            args.add(keyword);
        }
        if (day != null) {
            where.append(" AND inbound_time>=? AND inbound_time<?");
            args.add(day.atStartOfDay());
            args.add(day.plusDays(1).atStartOfDay());
        }
        if (carrier != null) {
            where.append(" AND carrier_name=?");
            args.add(carrier.getValue());
        }
        if (pending) where.append(" AND parcel_status=0 AND shelved_time IS NULL");
        if (pickupCode != null) {
            where.append(" AND pickup_code=?");
            args.add(pickupCode);
        }
        int total = db.queryForObject("SELECT count(*) FROM parcel" + where, Integer.class, args.toArray());
        args.add(size);
        args.add((page - 1L) * size);
        var items = db.query(SELECT + where + " ORDER BY inbound_time DESC,parcel_id DESC LIMIT ? OFFSET ?",
                this::parcel, args.toArray());
        var layers = db.query("SELECT shelf_no,layer_no,stored_count FROM shelf_location ORDER BY shelf_no,layer_no DESC",
                (rs,n) -> new InboundLedgerStatisticsByLayerInner(rs.getString(1),rs.getInt(2),rs.getInt(3)));
        var today = LocalDate.now(clock);
        var stats = db.queryForObject("""
                SELECT count(*) FILTER (WHERE today), count(*) FILTER (WHERE parcel_status=0),
                       count(*) FILTER (WHERE today AND packaging_status=1)
                FROM (SELECT parcel_status,packaging_status,inbound_time>=? AND inbound_time<? AS today FROM parcel) q
                """, (rs,n) -> new InboundLedgerStatistics(rs.getInt(1),rs.getInt(2),layers,rs.getInt(3)),
                today.atStartOfDay(), today.plusDays(1).atStartOfDay());
        return new InboundLedger(items, total, page, size, stats);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MeParcelsGet200Response mine(String id, Integer page, Integer size, String status) {
        int number = page == null ? 1 : page;
        int limit = size == null ? 20 : size;
        if (number < 1 || limit < 1 || limit > 100)
            throw new BusinessException(400, INVALID_INPUT, "请核对操作和输入条件！");
        String filter = " WHERE recipient_id=? AND " + switch (status == null ? "READY" : status) {
            case "READY" -> "parcel_status=0 AND shelved_time IS NOT NULL";
            case "OUT" -> "parcel_status=2";
            case "RETURNED" -> "parcel_status=3";
            default -> throw new BusinessException(400, INVALID_INPUT, "请核对操作和输入条件！");
        };
        int total = db.queryForObject("SELECT count(*) FROM parcel" + filter, Integer.class, id);
        var items = db.query("SELECT * FROM parcel" + filter + " ORDER BY inbound_time DESC,parcel_id DESC LIMIT ? OFFSET ?",
                (rs,n) -> {
                    int state = rs.getInt("parcel_status");
                    var item = new MyParcel(rs.getString("parcel_id"), state).carrierName(rs.getString("carrier_name"))
                            .waybillNo(rs.getString("waybill_no")).packagingStatus(rs.getInt("packaging_status"))
                            .inboundTime(date(rs,"inbound_time")).expireTime(date(rs,"expire_time"))
                            .shelvedTime(date(rs,"shelved_time"));
                    if (state == 0) item.pickupCode(rs.getString("pickup_code")).currentLocation(
                            rs.getBoolean("is_occupying") ? rs.getString("shelf_no") + " 号货架第 " + rs.getInt("layer_no") + " 层" : "超期区");
                    return item;
                }, id, limit, (number-1L)*limit);
        return new MeParcelsGet200Response(items,total,number,limit);
    }
}
