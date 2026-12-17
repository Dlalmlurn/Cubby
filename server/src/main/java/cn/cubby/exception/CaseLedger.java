package cn.cubby.exception;

import cn.cubby.api.model.*;
import cn.cubby.common.BusinessException;
import java.math.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static cn.cubby.common.ErrorCode.*;

@Service
@Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
public class CaseLedger {
    private final JdbcTemplate db;
    private final Clock clock;
    CaseLedger(JdbcTemplate db, Clock clock) { this.db = db; this.clock = clock; }

    // 日期限制作用于整件的首次登记时间，不能在聚合前过滤补充材料。
    private static final String CASES = """
            FROM (SELECT parcel_id,min(event_time) first_time,max(event_id) latest,
                  max(event_time) FILTER (WHERE action IN ('CLOSE','UPHOLD')) finish
                  FROM exception_event GROUP BY parcel_id) h
            JOIN parcel p USING(parcel_id) JOIN exception_event e ON e.event_id=h.latest WHERE true
            """;
    private static final String SELECT = "SELECT p.*,e.event_id,e.event_time,e.pending,h.first_time ";
    private static final String ORDER = " ORDER BY first_time DESC,p.parcel_id DESC";
    record Filter(String from, String to, String id, String waybill, Integer type, Integer status, String pending, boolean todo) {
        String where(List<Object> args) {
            var sql = new StringBuilder(CASES);
            try {
                LocalDate a = from==null ? null : LocalDate.parse(from);
                LocalDate b = to==null ? null : LocalDate.parse(to);
                if (a!=null && b!=null && a.isAfter(b)) throw invalid();
                if (a!=null) { sql.append(" AND first_time>=?"); args.add(a.atStartOfDay()); }
                if (b!=null) { sql.append(" AND first_time<?"); args.add(b.plusDays(1).atStartOfDay()); }
            } catch (DateTimeException ex) { throw invalid(); }
            if (type!=null && (type<0 || type>3) || status!=null && (status<0 || status>3)
                    || pending!=null && !Set.of("CLASSIFY","REVIEW","NONE").contains(pending)) throw invalid();
            if (id!=null) { sql.append(" AND p.parcel_id=?"); args.add(id); }
            if (waybill!=null) { sql.append(" AND p.waybill_no=?"); args.add(waybill); }
            if (type!=null) { sql.append(" AND p.exception_type=?"); args.add(type); }
            if (status!=null) { sql.append(" AND p.exception_status=?"); args.add(status); }
            if (pending!=null) { sql.append(" AND e.pending=?"); args.add(pending); }
            if (todo) sql.append(" AND (e.pending<>'NONE' OR p.exception_status IN (0,1))");
            return sql.toString();
        }
    }

    private static BusinessException invalid() {
        return new BusinessException(400,INVALID_QUERY,"请核对筛选条件和分页参数！");
    }

    private OffsetDateTime date(ResultSet rs, String column) throws SQLException {
        var value = rs.getObject(column,LocalDateTime.class);
        return value==null ? null : value.atZone(clock.getZone()).toOffsetDateTime();
    }

    private ExceptionCase row(ResultSet rs, int n) throws SQLException {
        var item = new ExceptionCase(rs.getString("parcel_id"),rs.getLong("event_id"),date(rs,"event_time"),
                ExceptionCase.PendingEnum.fromValue(rs.getString("pending")),
                ExceptionCase.ParcelStatusEnum.fromValue(rs.getInt("parcel_status")))
                .responsibleParty(rs.getString("responsible_party")).waybillNo(rs.getString("waybill_no"))
                .inboundOperId(rs.getString("inbound_oper_id")).firstRegisteredAt(date(rs,"first_time"))
                .returnReason(rs.getObject("return_reason",Integer.class)).returnTime(date(rs,"return_time"));
        if (rs.getObject("exception_status")!=null)
            item.exceptionStatus(ExceptionCase.ExceptionStatusEnum.fromValue(rs.getInt("exception_status")))
                    .exceptionType(ExceptionCase.ExceptionTypeEnum.fromValue(rs.getInt("exception_type")));
        return item;
    }

    public ExceptionsGet200Response list(int page, int size, Filter filter) {
        if (page<1 || size<1 || size>100) throw invalid();
        var args = new ArrayList<Object>();
        var where = filter.where(args);
        var groups = db.queryForList("""
                SELECT coalesce(p.exception_type::text,'UNCLASSIFIED') category,count(*) amount,
                    count(*) FILTER (WHERE p.exception_status>=2 AND e.pending='NONE') done,
                    coalesce(sum(extract(epoch FROM (finish-first_time)))
                        FILTER (WHERE p.exception_status>=2 AND e.pending='NONE'),0) seconds
                """ + where + " GROUP BY p.exception_type",args.toArray());
        int total=0, done=0;
        BigDecimal seconds = BigDecimal.ZERO;
        Map<String,Integer> distribution = new LinkedHashMap<>();
        for (var group : groups) {
            int count = ((Number)group.get("amount")).intValue();
            distribution.put((String)group.get("category"),count);
            total += count;
            done += ((Number)group.get("done")).intValue();
            seconds = seconds.add((BigDecimal)group.get("seconds"));
        }
        args.add(size);
        args.add((page-1L)*size);
        var rows = db.query(SELECT+where+ORDER+" LIMIT ? OFFSET ?",this::row,args.toArray());
        return new ExceptionsGet200Response(rows,total,page,size).byType(distribution)
                .successRate(total==0 ? null : BigDecimal.valueOf(done).divide(BigDecimal.valueOf(total),6,RoundingMode.HALF_UP))
                .avgHours(done==0 ? null : seconds.divide(BigDecimal.valueOf(done*3600L),2,RoundingMode.HALF_UP));
    }

    private String csv(String value) {
        if (value.stripLeading().matches("(?s)^[=+@-].*")) value = "'" + value;
        return "\"" + value.replace("\"","\"\"") + "\"";
    }

    public ByteArrayResource export(Filter filter) {
        var args = new ArrayList<Object>();
        String sql = SELECT + filter.where(args) + ORDER;
        StringBuilder text = new StringBuilder("\ufeff包裹编号,运单号,首次登记,异常类型,进度,待办,最后更新\r\n");
        db.query(sql,rs -> {
            var item = row(rs,0);
            text.append(csv(item.getParcelId())).append(',').append(csv(item.getWaybillNo())).append(',')
                    .append(item.getFirstRegisteredAt()).append(',').append(item.getExceptionType()==null ? "待分类" :
                            List.of("丢失","错拿","破损","去向无法确认").get(item.getExceptionType().getValue()))
                    .append(',').append(item.getExceptionStatus()==null ? "—" :
                            List.of("待调查","处理中","已找回","已结案").get(item.getExceptionStatus().getValue()))
                    .append(',').append(item.getPending()).append(',').append(item.getEventTime()).append("\r\n");
        },args.toArray());
        return new ByteArrayResource(text.toString().getBytes(StandardCharsets.UTF_8));
    }

    public ExceptionCase detail(String id) {
        var result = db.query(SELECT+CASES+" AND p.parcel_id=?",this::row,id).stream().findFirst()
                .orElseThrow(() -> Evidence.missing(false));
        result.inboundPhotoRefs(db.queryForList("SELECT photo_ref FROM inbound_photo WHERE parcel_id=? ORDER BY photo_id",
                String.class,id));
        var pickup = db.query("SELECT * FROM pickup_record WHERE parcel_id=?", (rs,n) ->
                new ExceptionCasePickupRecord().pickerId(rs.getString("picker_id")).operId(rs.getString("oper_id"))
                        .registerTime(date(rs,"register_time")).photoRef(rs.getString("photo_ref"))
                        .pickupMethod(rs.getInt("pickup_method")).pickerRelation(rs.getObject("picker_relation",Integer.class)),id)
                .stream().findFirst().orElse(null);
        result.pickupRecord(pickup).photoState(pickup==null ? ExceptionCase.PhotoStateEnum.NO_PICKUP :
                pickup.getPhotoRef()==null ? ExceptionCase.PhotoStateEnum.NO_PHOTO : ExceptionCase.PhotoStateEnum.AVAILABLE);
        return result.events(db.query("SELECT * FROM exception_event WHERE parcel_id=? ORDER BY event_id", (rs,n) ->
                new ExceptionCaseEventsInner().eventId(rs.getLong("event_id")).eventTime(date(rs,"event_time"))
                        .source(ExceptionCaseEventsInner.SourceEnum.fromValue(rs.getString("source")))
                        .action(ExceptionCaseEventsInner.ActionEnum.fromValue(rs.getString("action")))
                        .text(rs.getString("text")).evidenceRefs(Arrays.asList((String[])rs.getArray("evidence_refs").getArray()))
                        .userId(rs.getString("user_id")).operId(rs.getString("oper_id")).pending(rs.getString("pending"))
                        .exceptionType(rs.getInt("exception_type")).previousType(rs.getObject("previous_type",Integer.class))
                        .handling(rs.getString("handling")).lastEventId(rs.getObject("last_event_id")==null
                                ? null : Math.toIntExact(rs.getLong("last_event_id"))),id));
    }
}
