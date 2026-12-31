package cn.cubby.account;

import cn.cubby.api.model.*;
import cn.cubby.common.BusinessException;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static cn.cubby.common.ErrorCode.*;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class AccountLedger {
    private final JdbcTemplate db;
    private final Clock clock;

    AccountLedger(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    private record Page(int number, int size) {
        static Page of(Integer page, Integer size) {
            int n = page == null ? 1 : page;
            int s = size == null ? 20 : size;
            if (n < 1 || s < 1 || s > 100) throw new BusinessException(400, INVALID_INPUT, "请核对操作和输入条件！");
            return new Page(n,s);
        }
        long offset() { return (number - 1L) * size; }
    }

    private OffsetDateTime date(ResultSet rs, String name) throws SQLException {
        var value = rs.getObject(name, LocalDateTime.class);
        return value == null ? null : value.atZone(clock.getZone()).toOffsetDateTime();
    }

    private BusinessException unavailable() {
        return new BusinessException(404, RECORD_UNAVAILABLE, "记录不存在或无权查看！");
    }

    @Transactional
    public Account profile(String id, boolean lock) {
        return db.query("SELECT * FROM user_account WHERE user_id=?" + (lock ? " FOR UPDATE" : ""),
                (rs,n) -> new Account().userId(id).mobile(rs.getString("mobile")).userName(rs.getString("user_name")),id)
                .stream().findFirst().orElseThrow(this::unavailable);
    }

    public OperatorsGet200Response operators(Integer page, Integer size) {
        Page p = Page.of(page,size);
        var rows = db.query("SELECT oper_id,oper_name FROM operator ORDER BY oper_id LIMIT ? OFFSET ?",
                (rs,n) -> new OperatorProfile(rs.getString(1),rs.getString(2)),p.size,p.offset());
        return new OperatorsGet200Response(rows,operatorCount(),p.number,p.size);
    }

    private int operatorCount() {
        return db.queryForObject("SELECT count(*) FROM operator",Integer.class);
    }

    public AccountsGet200Response list(Integer page, Integer size, String id, String name, String mobile) {
        Page p = Page.of(page,size);
        var args = new ArrayList<Object>();
        var filter = new StringBuilder(" WHERE true");
        if (id != null) { filter.append(" AND user_id=?"); args.add(id.strip()); }
        if (name != null) { filter.append(" AND strpos(user_name,?)>0"); args.add(name.strip()); }
        if (mobile != null) {
            if (!mobile.strip().matches("1[3-9][0-9]{9}")) throw new BusinessException(400,INVALID_INPUT,"请核对操作和输入条件！");
            filter.append(" AND mobile=?");
            args.add(mobile.strip());
        }
        int total = db.queryForObject("SELECT count(*) FROM user_account" + filter,Integer.class,args.toArray());
        args.add(p.size);
        args.add(p.offset());
        // 先取当页账户，两个独立子查询避免多件包裹和多笔订单交叉放大。
        var rows = db.query("""
                SELECT u.*, (SELECT count(*) FROM parcel WHERE recipient_id=u.user_id AND parcel_status=0) stock,
                       (SELECT count(*) FROM send_order WHERE sender_id=u.user_id) orders
                FROM (SELECT user_id,user_name,overlay(mobile placing '****' from 4 for 4) masked
                      FROM user_account
                """ + filter + " ORDER BY user_id LIMIT ? OFFSET ?) u ORDER BY user_id",
                (rs,n) -> new AccountsGet200ResponseItemsInner(rs.getString("user_id"),rs.getString("masked"),
                        rs.getInt("stock"),rs.getInt("orders")).userName(rs.getString("user_name")),args.toArray());
        return new AccountsGet200Response(rows,total,p.number,p.size).operatorCount(operatorCount())
                .accountCount(db.queryForObject("SELECT count(*) FROM user_account",Integer.class));
    }

    private String csv(String value) {
        if (value == null) return "";
        if (value.stripLeading().matches("(?s)^[=+@-].*")) value = "'" + value;
        return "\"" + value.replace("\"","\"\"") + "\"";
    }

    public ByteArrayResource export(String id, String name, String mobile) {
        var out = new StringBuilder("\ufeff账户编号,姓名,主手机号,在库件数,订单数\r\n");
        for (int page = 1; ; page++) {
            var result = list(page,100,id,name,mobile);
            for (var user : result.getItems()) {
                out.append(csv(user.getUserId())).append(',').append(csv(user.getUserName())).append(',')
                        .append(csv(user.getMaskedMobile())).append(',').append(user.getInStock()).append(',')
                        .append(user.getOrders()).append("\r\n");
            }
            if (page * 100L >= result.getTotal()) break;
        }
        return new ByteArrayResource(out.toString().getBytes(StandardCharsets.UTF_8));
    }

    public MyParcel parcel(String user, String id) {
        return db.query("""
                SELECT p.*,
                       CASE WHEN p.parcel_status=0 THEN (
                         SELECT r.request_id FROM refusal_request r
                         WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL
                         ORDER BY r.request_id DESC LIMIT 1
                       ) END AS pending_refusal_request_id,
                       ARRAY(SELECT photo_ref FROM inbound_photo WHERE parcel_id=p.parcel_id ORDER BY photo_id) refs
                FROM parcel p WHERE p.parcel_id=? AND p.recipient_id=?
                """, (rs,n) -> parcelRow(rs)
                        .pendingRefusalRequestId(rs.getObject("pending_refusal_request_id",Long.class))
                        .photoRefs(Arrays.asList((String[])rs.getArray("refs").getArray())),id,user)
                .stream().findFirst().orElseThrow(this::unavailable);
    }

    private MyParcel parcelRow(ResultSet rs) throws SQLException {
        int state = rs.getInt("parcel_status");
        var result = new MyParcel(rs.getString("parcel_id"),state).carrierName(rs.getString("carrier_name"))
                .waybillNo(rs.getString("waybill_no")).packagingStatus(rs.getInt("packaging_status"))
                .inboundTime(date(rs,"inbound_time")).expireTime(date(rs,"expire_time"))
                .shelvedTime(date(rs,"shelved_time")).returnTime(date(rs,"return_time"))
                .returnReason(rs.getObject("return_reason",Integer.class));
        if (state == 0 && result.getShelvedTime() != null)
            result.pickupCode(rs.getString("pickup_code")).currentLocation(rs.getBoolean("is_occupying")
                    ? rs.getString("shelf_no") + " 号货架第 " + rs.getInt("layer_no") + " 层" : "超期区");
        return result;
    }

    private static final String PICKUPS = """
            FROM pickup_record r JOIN parcel p USING(parcel_id)
            WHERE (p.recipient_id=? OR r.picker_id=?)
            """;
    private static final String HISTORY = """
            SELECT p.*,r.pickup_id,r.register_time,r.pickup_method,r.picker_relation,
                EXISTS(SELECT 1 FROM exception_event e WHERE e.parcel_id=p.parcel_id AND handling='LOST') lost
            """ + PICKUPS;

    private MyPickup history(ResultSet rs, String user) throws SQLException {
        var item = new MyPickup(rs.getLong("pickup_id"),date(rs,"register_time"),rs.getInt("pickup_method"))
                .pickerRelation(rs.getObject("picker_relation",Integer.class));
        if (user.equals(rs.getString("recipient_id"))) item.parcel(parcelRow(rs)).confirmedLost(rs.getBoolean("lost"));
        return item;
    }

    public MePickupsGet200Response pickups(String user, Integer page, Integer size) {
        Page p = Page.of(page,size);
        int total = db.queryForObject("SELECT count(*) " + PICKUPS,Integer.class,user,user);
        var rows = db.query(HISTORY + " ORDER BY register_time DESC,pickup_id DESC LIMIT ? OFFSET ?",
                (rs,n) -> history(rs,user),user,user,p.size,p.offset());
        return new MePickupsGet200Response(rows,total,p.number,p.size);
    }

    public MyPickup pickup(String user, String id) {
        long key;
        try { key = Long.parseLong(id); } catch (NumberFormatException e) { throw unavailable(); }
        return db.query(HISTORY + " AND pickup_id=?", (rs,n) -> history(rs,user),user,user,key)
                .stream().findFirst().orElseThrow(this::unavailable);
    }

    public MeFeedbacksGet200Response feedback(String user, Integer page, Integer size) {
        Page p = Page.of(page,size);
        int total = db.queryForObject("SELECT count(*) FROM exception_event WHERE user_id=?",Integer.class,user);
        var rows = db.query("""
                SELECT e.*,p.exception_status,
                    (SELECT pending FROM exception_event WHERE parcel_id=e.parcel_id ORDER BY event_id DESC LIMIT 1) todo,
                    (SELECT text FROM exception_event WHERE parcel_id=e.parcel_id AND action='CLOSE'
                     ORDER BY event_id DESC LIMIT 1) conclusion
                FROM exception_event e JOIN parcel p USING(parcel_id) WHERE e.user_id=?
                ORDER BY event_time DESC,event_id DESC LIMIT ? OFFSET ?
                """, (rs,n) -> new MyFeedback(rs.getString("parcel_id"),rs.getLong("event_id"),date(rs,"event_time"),
                        rs.getString("text"),Arrays.asList((String[])rs.getArray("evidence_refs").getArray()),
                        MyFeedback.PendingEnum.fromValue(rs.getString("todo")))
                        .exceptionStatus(rs.getObject("exception_status",Integer.class)).publicConclusion(rs.getString("conclusion")),
                user,p.size,p.offset());
        return new MeFeedbacksGet200Response(rows,total,p.number,p.size);
    }

    private Notice notice(ResultSet rs, int n) throws SQLException {
        return new Notice().messageId(rs.getLong("message_id")).title(rs.getString("title")).content(rs.getString("content"))
                .createdTime(date(rs,"created_time")).readTime(date(rs,"read_time"));
    }

    public MeNoticesGet200Response messages(String user, Integer page, Integer size, boolean unread) {
        Page p = Page.of(page,size);
        String filter = " FROM notice_message WHERE recipient_id=?" + (unread ? " AND read_time IS NULL" : "");
        int total = db.queryForObject("SELECT count(*)" + filter,Integer.class,user);
        var rows = db.query("SELECT *" + filter + " ORDER BY created_time DESC,message_id DESC LIMIT ? OFFSET ?",
                this::notice,user,p.size,p.offset());
        return new MeNoticesGet200Response(rows,total,p.number,p.size);
    }

    @Transactional
    public Notice read(String user, int id) {
        return db.query("""
                UPDATE notice_message SET read_time=coalesce(read_time,greatest(created_time,?))
                WHERE recipient_id=? AND message_id=? RETURNING *
                """, this::notice,LocalDateTime.now(clock).withNano(0),user,id)
                .stream().findFirst().orElseThrow(this::unavailable);
    }
}
