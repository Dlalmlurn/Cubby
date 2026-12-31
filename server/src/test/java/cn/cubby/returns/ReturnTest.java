package cn.cubby.returns;

import cn.cubby.AcceptanceTest;
import cn.cubby.exception.ParcelFlow;
import com.fasterxml.jackson.databind.JsonNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class ReturnTest extends AcceptanceTest {
    static final String MOBILE = "13800000001";
    String staff;
    String kiosk;
    @Autowired ParcelFlow.Returns flow;
    @Autowired TransactionTemplate tx;

    @BeforeEach
    void setup() throws Exception {
        db.update("INSERT INTO shelf_location(shelf_no,layer_no) VALUES ('01',1),('01',2)");
        staff = operator();
        kiosk = submit("device-sessions", Map.of("deviceId", "KIOSK-01", "credential", "device-test"), null, 200)
                .path("accessToken").asText();
    }

    String create(String bill, String mobile, boolean shelve) throws Exception {
        return create(bill, mobile, shelve, false);
    }

    String create(String bill, String mobile, boolean shelve, boolean redelivery) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("waybillNo", bill, "carrierName", "EMS",
                "recipientMobile", mobile, "shelfNo", "01", "layerNo", 2, "packagingStatus", 0));
        if (redelivery) body.put("redeliveryConfirmed", true);
        String id = submit("parcels", body, staff, 201).get("parcel").get("parcelId").asText();
        if (shelve) shelve(id);
        return id;
    }

    void shelve(String id) throws Exception {
        submit("parcels/" + id + "/shelving", Map.of("actualShelfNo", "01", "actualLayerNo", 2), staff, 200);
    }

    /** 按截止时间调整到件时间、保管时限和提醒时点，保持三条约束一致。 */
    void expireAt(String id, String expire) {
        LocalDateTime time = LocalDateTime.parse(expire.replace(' ', 'T'));
        db.update("UPDATE parcel SET inbound_time=?,keep_hours=72,remind_time=?,expire_time=? WHERE parcel_id=?",
                time.minusHours(72), time.minusHours(48), time, id);
    }

    String code(String id) {
        return db.queryForObject("SELECT pickup_code FROM parcel WHERE parcel_id=?", String.class, id);
    }

    int stored() {
        return db.queryForObject("SELECT stored_count FROM shelf_location WHERE shelf_no='01' AND layer_no=2", Integer.class);
    }

    int count(String sql) {
        return db.queryForObject("SELECT count(*) FROM " + sql, Integer.class);
    }

    String userId(String mobile) {
        return db.queryForObject("SELECT user_id FROM user_account WHERE mobile=?", String.class, mobile);
    }

    JsonNode refuse(String token, String id, String callback, int expected) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("confirmed", true);
        if (callback != null) body.put("callbackMobile", callback);
        return submit("parcels/" + id + "/refusal", body, token, expected);
    }

    JsonNode withdraw(String token, String id, long requestId, String callback, int expected) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("confirmed", true);
        body.put("requestId", requestId);
        if (callback != null) body.put("callbackMobile", callback);
        return submit("parcels/" + id + "/refusal-withdrawal", body, token, expected);
    }

    Map<String, Object> returnBody(String carrier, Integer reason, boolean handedOver, String time) {
        Map<String, Object> body = new HashMap<>();
        if (carrier != null) body.put("carrierName", carrier);
        if (reason != null) body.put("reason", reason);
        body.put("handedOver", handedOver);
        if (time != null) body.put("returnTime", time);
        return body;
    }

    JsonNode returning(String id, String carrier, Integer reason, boolean handedOver, String time, int expected)
            throws Exception {
        return submit("parcels/" + id + "/return", returnBody(carrier, reason, handedOver, time), staff, expected);
    }

    void rebind(String token, String newMobile) throws Exception {
        submit("verification-codes", Map.of("mobile", newMobile, "purpose", "REBIND"), token, 200);
        String value = lastSms.get();
        request(put("/api/me/mobile").contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("mobile", newMobile, "code", value))), token, 200);
    }

    byte[] jpeg() throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpeg", out);
        return out.toByteArray();
    }

    String upload(String parcelId) throws Exception {
        var file = new MockMultipartFile("photo", "现场.jpg", "image/jpeg", jpeg());
        return request(multipart("/api/parcels/" + parcelId + "/pickup-photo").file(file), kiosk, 200).asText();
    }

    String identity(String userToken) throws Exception {
        return request(post("/api/me/identity-code"), userToken, 200).path("identityCode").asText();
    }

    @Test @DisplayName("TC-I01-01 本人申请与重复受理")
    void applyAndRepeat() throws Exception {
        String u1 = register(MOBILE);
        String u2 = register("13800000002");
        String p1 = create("TEST-I101", MOBILE, true);
        assertThat(stored()).isOne();

        var denied = refuse(u2, p1, null, 404);
        assertThat(denied.path("code").asText()).isEqualTo("RETURN_NOT_FOUND");
        assertThat(denied.path("message").asText()).contains("未找到可办理的包裹");
        var first = refuse(u1, p1, null, 201);
        assertThat(first.path("parcelId").asText()).isEqualTo(p1);
        assertThat(first.path("requestedTime").asText()).isEqualTo("2026-06-01T10:00:00+08:00");
        assertThat(first.path("source").asInt()).isZero();
        assertThat(first.path("status").asText()).isEqualTo("PENDING");
        long requestId = first.path("requestId").asLong();
        assertThat(requestId).isPositive();
        assertThat(count("refusal_request")).isOne();
        assertThat(db.queryForObject("SELECT return_reason FROM parcel WHERE parcel_id=?", Integer.class, p1)).isNull();
        assertThat(db.queryForObject("SELECT return_time FROM parcel WHERE parcel_id=?", Object.class, p1)).isNull();
        assertThat(db.queryForObject("SELECT is_occupying FROM parcel WHERE parcel_id=?", Boolean.class, p1)).isTrue();

        var again = refuse(u1, p1, null, 200);
        assertThat(again.path("requestId").asLong()).isEqualTo(requestId);
        assertThat(again.path("requestedTime").asText()).isEqualTo(first.path("requestedTime").asText());
        assertThat(again.path("source").asInt()).isZero();
        assertThat(count("refusal_request")).isOne();
        assertThat(submit("pickup-lookup", Map.of("pickupCode", code(p1)), kiosk, 409).path("code").asText())
                .isEqualTo("PICKUP_BLOCKED");
        assertThat(stored()).isOne();
        assertThat(code(p1)).isNotNull();

        var ledger = request(get("/api/returns?status=PENDING"), staff, 200);
        assertThat(ledger.path("total").asInt()).isOne();
        assertThat(ledger.at("/items/0/parcelId").asText()).isEqualTo(p1);
        assertThat(ledger.at("/items/0/reason").asInt()).isOne();
        assertThat(ledger.at("/items/0/requestId").asLong()).isEqualTo(requestId);
        assertThat(ledger.at("/items/0/requestedTime").asText()).isEqualTo("2026-06-01T10:00:00+08:00");
        assertThat(ledger.at("/items/0/source").asInt()).isZero();
        assertThat(ledger.at("/items/0/status").asText()).isEqualTo("PENDING");
        assertThat(ledger.at("/items/0/location").asText()).isEqualTo("01 号货架第 2 层");
        assertThat(ledger.at("/items/0/occupied").asBoolean()).isTrue();
        assertThat(ledger.at("/items/0/recipientTail").asText()).isEqualTo("0001");
        assertThat(ledger.path("pendingCount").asInt()).isOne();
    }

    @Test @DisplayName("TC-I01-01 TC-I01-06 Bug #83 本人详情只返回在库件当前未撤回的申请编号")
    void pendingRefusalInParcelDetail() throws Exception {
        String user = register(MOBILE);
        String id = create("TEST-I083", MOBILE, true);
        String path = "/api/me/parcels/" + id;
        String field = "pendingRefusalRequestId";
        assertThat(request(get(path), user, 200).path(field).isNull()).isTrue();

        long first = refuse(user, id, null, 201).required("requestId").asLong();
        assertThat(request(get(path), user, 200).required(field).asLong()).isEqualTo(first);
        withdraw(user, id, first, null, 200);
        assertThat(request(get(path), user, 200).path(field).isNull()).isTrue();

        var second = refuse(user, id, null, 201);
        long current = second.required("requestId").asLong();
        assertThat(current).isNotEqualTo(first);
        assertThat(request(get(path), user, 200).required(field).asLong()).isEqualTo(current);
        returning(id, "EMS", 1, true, second.required("requestedTime").asText(), 200);
        assertThat(request(get(path), user, 200).path(field).isNull()).isTrue();
    }

    @Test @DisplayName("TC-I01-02 工作人员代办")
    void staffApply() throws Exception {
        String u2 = register("13800000002");
        String p2 = create("TEST-I102", "13800000002", true);
        String p3 = create("TEST-I103", "13800000003", true);
        rebind(u2, "13800000009");

        var wrong = refuse(staff, p2, "13800000002", 400);
        assertThat(wrong.path("code").asText()).isEqualTo("INVALID_CONSENT");
        assertThat(wrong.path("message").asText()).contains("核实收件人身份");
        assertThat(count("refusal_request")).isZero();
        var current = refuse(staff, p2, " +8613800000009 ", 201);
        assertThat(current.path("source").asInt()).isOne();
        assertThat(current.path("status").asText()).isEqualTo("PENDING");
        assertThat(db.queryForObject("SELECT request_source FROM refusal_request WHERE parcel_id=?", Integer.class, p2))
                .isOne();
        assertThat(db.queryForObject("SELECT oper_id FROM refusal_request WHERE parcel_id=?", String.class, p2))
                .isEqualTo("OP01");

        var notConfirmed = submit("parcels/" + p3 + "/refusal", Map.of("confirmed", false,
                "callbackMobile", "13800000003"), staff, 400);
        assertThat(notConfirmed.path("code").asText()).isEqualTo("INVALID_CONSENT");
        assertThat(count("refusal_request WHERE parcel_id='" + p3 + "'")).isZero();
        var bound = refuse(staff, p3, "13800000003", 201);
        assertThat(bound.path("source").asInt()).isOne();
        assertThat(db.queryForObject("SELECT oper_id FROM refusal_request WHERE parcel_id=?", String.class, p3))
                .isEqualTo("OP01");
    }

    @Test @DisplayName("TC-I01-03 离库件和权限限制")
    void leftStock() throws Exception {
        String u1 = register(MOBILE);
        String p4 = create("TEST-I104", MOBILE, true);
        String p5 = create("TEST-I105", MOBILE, true);
        db.update("UPDATE parcel SET parcel_status=2,is_occupying=false WHERE parcel_id=?", p4);
        db.update("UPDATE parcel SET parcel_status=3,return_reason=0,return_time=inbound_time,is_occupying=false WHERE parcel_id=?", p5);
        db.update("UPDATE shelf_location SET stored_count=0 WHERE shelf_no='01' AND layer_no=2");

        var picked = refuse(u1, p4, null, 409);
        assertThat(picked.path("code").asText()).isEqualTo("ALREADY_PICKED_UP");
        assertThat(picked.path("message").asText()).isEqualTo("该包裹已出库，无法拒收！");
        var returned = refuse(u1, p5, null, 409);
        assertThat(returned.path("code").asText()).isEqualTo("ALREADY_RETURNED");
        assertThat(returned.path("message").asText()).isEqualTo("该包裹已退回，无法拒收！");
        assertThat(count("refusal_request")).isZero();

        assertThat(request(get("/api/returns"), u1, 403).path("code").asText()).isEqualTo("STAFF_ONLY");
        assertThat(submit("parcels/" + p4 + "/return", returnBody("EMS", 0, true, "2026-06-01T10:05:00+08:00"), u1, 403)
                .path("code").asText()).isEqualTo("STAFF_ONLY");
        assertThat(request(get("/api/parcels/" + p4 + "/return"), u1, 403).path("code").asText()).isEqualTo("STAFF_ONLY");
        assertThat(request(get("/api/me/parcels/" + p4), u1, 200).path("parcelStatus").asInt()).isEqualTo(2);
    }

    @Test @DisplayName("TC-I01-04 超期和拒收合并待办")
    void pendingMerge() throws Exception {
        String u1 = register(MOBILE);
        String p6 = create("TEST-I106", MOBILE, true);
        String p7 = create("TEST-I107", MOBILE, true);
        String p8 = create("TEST-I108", MOBILE, true);
        String p9 = create("TEST-I109", MOBILE, true);
        expireAt(p6, "2026-06-01 09:30");
        expireAt(p7, "2026-06-01 09:00");
        expireAt(p8, "2026-06-01 10:00");
        expireAt(p9, "2026-06-01 09:00");
        db.update("UPDATE parcel SET exception_type=0,exception_status=1,exception_record='调查中' WHERE parcel_id=?", p9);
        refuse(u1, p6, null, 201);
        assertThat(stored()).isEqualTo(4);

        var page1 = request(get("/api/returns?status=PENDING&carrierName=EMS&pageSize=1"), staff, 200);
        assertThat(page1.path("total").asInt()).isEqualTo(2);
        assertThat(page1.path("pendingCount").asInt()).isEqualTo(2);
        assertThat(page1.path("returnedCount").asInt()).isZero();
        assertThat(page1.path("overdueRatio").isNull()).isTrue();
        assertThat(page1.path("refusalRatio").isNull()).isTrue();
        assertThat(page1.path("meanSeconds").isNull()).isTrue();
        assertThat(page1.at("/byCarrier/EMS").asInt()).isEqualTo(2);
        assertThat(page1.path("items").size()).isOne();
        assertThat(page1.at("/items/0/parcelId").asText()).isEqualTo(p6);
        assertThat(page1.at("/items/0/reason").asInt()).isOne();
        assertThat(page1.at("/items/0/requestedTime").asText()).isEqualTo("2026-06-01T10:00:00+08:00");
        var page2 = request(get("/api/returns?status=PENDING&carrierName=EMS&pageSize=1&page=2"), staff, 200);
        assertThat(page2.path("total").asInt()).isEqualTo(2);
        assertThat(page2.at("/items/0/parcelId").asText()).isEqualTo(p7);
        assertThat(page2.at("/items/0/reason").asInt()).isZero();
        assertThat(page2.at("/items/0/requestedTime").isNull()).isTrue();
        assertThat(page2.at("/items/0/expireTime").asText()).isEqualTo("2026-06-01T09:00:00+08:00");

        var csv = mvc.perform(get("/api/returns?status=PENDING&carrierName=EMS&exportCsv=true")
                        .accept("text/csv").header("Authorization", "Bearer " + staff))
                .andReturn().getResponse();
        assertThat(csv.getStatus()).isEqualTo(200);
        assertThat(csv.getContentType()).startsWith("text/csv");
        assertThat(csv.getHeader("Content-Disposition")).contains("returns.csv");
        String text = csv.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(text).contains("包裹编号", "运单号", "当前位置", "保管截止时间", "实际交接时间");
        assertThat(text).contains(p6, p7).doesNotContain(p8, p9);
        assertThat(stored()).isEqualTo(4);
        assertThat(db.queryForObject("SELECT is_occupying FROM parcel WHERE parcel_id=?", Boolean.class, p7)).isTrue();

        String photo = upload(p7);
        String valid = identity(u1);
        submit("pickups", Map.of("parcelId", p7, "pickupCode", code(p7), "identityCode", valid,
                "matched", true, "photoRef", photo), kiosk, 201);
        assertThat(stored()).isEqualTo(3);
        assertThat(request(get("/api/returns?status=PENDING&carrierName=EMS"), staff, 200).path("total").asInt())
                .isOne();
        var stale = returning(p7, "EMS", 0, true, "2026-06-01T10:15:00+08:00", 409);
        assertThat(stale.path("code").asText()).isEqualTo("RETURN_AFTER_PICKUP");
        assertThat(stale.path("message").asText()).isEqualTo("该包裹已出库，无法登记退回！");
    }

    @Test @DisplayName("TC-I01-05 先拒收后上架和关联")
    void refuseBeforeShelving() throws Exception {
        String u1 = register(MOBILE);
        String p20 = create("TEST-I120", MOBILE, false);
        String p21 = create("TEST-I121", "13800000021", false);
        assertThat(stored()).isZero();

        var self = refuse(u1, p20, null, 403);
        assertThat(self.path("code").asText()).isEqualTo("STAFF_ASSISTANCE_REQUIRED");
        assertThat(self.path("message").asText()).contains("尚未上架");
        var byOwner = refuse(staff, p20, MOBILE, 201);
        assertThat(byOwner.path("source").asInt()).isOne();
        long r20 = byOwner.path("requestId").asLong();
        var other = refuse(staff, p21, "13800000021", 201);
        assertThat(other.path("source").asInt()).isOne();
        assertThat(count("refusal_request")).isEqualTo(2);
        assertThat(db.queryForObject("SELECT is_occupying FROM parcel WHERE parcel_id=?", Boolean.class, p20)).isFalse();

        var s20 = submit("parcels/" + p20 + "/shelving", Map.of("actualShelfNo", "01", "actualLayerNo", 2), staff, 200);
        var s21 = submit("parcels/" + p21 + "/shelving", Map.of("actualShelfNo", "01", "actualLayerNo", 2), staff, 200);
        assertThat(s20.path("smsResult").asText()).isEqualTo("SKIPPED");
        assertThat(s21.path("smsResult").asText()).isEqualTo("SKIPPED");
        assertThat(stored()).isEqualTo(2);
        String u21 = register("13800000021");
        assertThat(db.queryForObject("SELECT recipient_id FROM parcel WHERE parcel_id=?", String.class, p21))
                .isEqualTo(userId("13800000021"));
        assertThat(count("notice_message WHERE title='取件通知'")).isZero();
        verify(sms, never()).send(anyString(), contains("取件码"));
        assertThat(submit("pickup-lookup", Map.of("pickupCode", code(p20)), kiosk, 409).path("code").asText())
                .isEqualTo("PICKUP_BLOCKED");
        assertThat(submit("pickup-lookup", Map.of("pickupCode", code(p21)), kiosk, 409).path("code").asText())
                .isEqualTo("PICKUP_BLOCKED");
        assertThat(count("pickup_record")).isZero();

        var withdrawn = withdraw(u1, p20, r20, null, 200);
        assertThat(withdrawn.path("status").asText()).isEqualTo("IN_STOCK");
        assertThat(withdrawn.path("location").asText()).isEqualTo("01 号货架第 2 层");
        assertThat(withdrawn.path("pickupCode").asText()).isEqualTo(code(p20));
        assertThat(withdrawn.path("withdrawnTime").asText()).isEqualTo("2026-06-01T10:00:00+08:00");
        assertThat(count("notice_message WHERE title='取件通知'")).isZero();
        assertThat(stored()).isEqualTo(2);
        assertThat(submit("pickup-lookup", Map.of("pickupCode", code(p20)), kiosk, 200).path("parcelId").asText())
                .isEqualTo(p20);
        assertThat(submit("pickup-lookup", Map.of("pickupCode", code(p21)), kiosk, 409).path("code").asText())
                .isEqualTo("PICKUP_BLOCKED");
        assertThat(submit("pickup-lookup", Map.of("pickupCode", code(p21)), kiosk, 409).path("message").asText())
                .contains("拒收或调查");
    }

    @Test @DisplayName("TC-I01-06 撤回、重新拒收和超期退回")
    void withdrawReapplyExpire() throws Exception {
        String p22 = create("TEST-I122", "13800000022", false);
        expireAt(p22, "2026-06-01 10:00");
        advance(60);
        var first = refuse(staff, p22, "13800000022", 201);
        long r1 = first.path("requestId").asLong();

        var w1 = withdraw(staff, p22, r1, "13800000022", 200);
        assertThat(w1.path("status").asText()).isEqualTo("OVERDUE");
        assertThat(w1.path("location").asText()).isEqualTo("待上架");
        assertThat(w1.path("pickupCode").isNull()).isTrue();
        var pending = request(get("/api/returns?status=PENDING&carrierName=EMS"), staff, 200);
        assertThat(pending.path("total").asInt()).isOne();
        assertThat(pending.at("/items/0/parcelId").asText()).isEqualTo(p22);
        assertThat(pending.at("/items/0/reason").asInt()).isZero();
        assertThat(pending.at("/items/0/location").asText()).isEqualTo("待上架");
        assertThat(pending.at("/items/0/occupied").asBoolean()).isFalse();
        assertThat(pending.at("/items/0/requestedTime").isNull()).isTrue();
        assertThat(stored()).isZero();

        var second = refuse(staff, p22, "13800000022", 201);
        long r2 = second.path("requestId").asLong();
        assertThat(r2).isNotEqualTo(r1);
        var replay = withdraw(staff, p22, r1, "13800000022", 409);
        assertThat(replay.path("code").asText()).isEqualTo("INVALID_WITHDRAWAL");
        assertThat(replay.path("message").asText()).isEqualTo("无法撤回，请刷新包裹详情核对！");
        var listed = request(get("/api/returns?status=PENDING&carrierName=EMS"), staff, 200);
        assertThat(listed.path("total").asInt()).isOne();
        assertThat(listed.at("/items/0/reason").asInt()).isOne();
        assertThat(listed.at("/items/0/requestId").asLong()).isEqualTo(r2);
        var detail = request(get("/api/parcels/" + p22 + "/return"), staff, 200);
        assertThat(detail.path("requestId").asLong()).isEqualTo(r2);
        assertThat(detail.path("source").asInt()).isOne();
        assertThat(detail.path("status").asText()).isEqualTo("PENDING");
        assertThat(detail.path("reason").asInt()).isOne();

        withdraw(staff, p22, r2, "13800000022", 200);
        advance(180);
        var done = returning(p22, "EMS", 0, true, "2026-06-01T10:02:00+08:00", 200);
        assertThat(done.path("reason").asInt()).isZero();
        assertThat(done.path("returnTime").asText()).isEqualTo("2026-06-01T10:02:00+08:00");
        assertThat(done.path("parcelStatus").asInt()).isEqualTo(3);
        assertThat(done.path("occupied").asBoolean()).isFalse();
        assertThat(done.path("reused").asBoolean()).isFalse();
        assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p22)).isEqualTo(3);
        assertThat(db.queryForObject("SELECT return_reason FROM parcel WHERE parcel_id=?", Integer.class, p22)).isZero();
        assertThat(db.queryForObject("SELECT return_time FROM parcel WHERE parcel_id=?", LocalDateTime.class, p22))
                .isEqualTo(LocalDateTime.parse("2026-06-01T10:02:00"));
        assertThat(db.queryForObject("SELECT is_occupying FROM parcel WHERE parcel_id=?", Boolean.class, p22)).isFalse();
        assertThat(stored()).isZero();
        assertThat(count("pickup_record")).isZero();
        assertThat(count("parcel WHERE pickup_code='" + code(p22) + "' AND parcel_status=0")).isZero();
        assertThat(withdraw(staff, p22, r2, "13800000022", 409).path("code").asText()).isEqualTo("INVALID_WITHDRAWAL");
    }

    @Test @DisplayName("TC-I02-01 超期交接、登记与重试")
    void overdueReturn() throws Exception {
        String p10 = create("TEST-I201", "13800000010", true);
        expireAt(p10, "2026-06-01 10:00");
        advance(3600);
        assertThat(stored()).isOne();

        var notHanded = returning(p10, "EMS", 0, false, null, 400);
        assertThat(notHanded.path("code").asText()).isEqualTo("HANDOVER_REQUIRED");
        assertThat(notHanded.path("message").asText()).isEqualTo("尚未完成实物交接，请保留待办！");
        assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p10)).isZero();
        assertThat(stored()).isOne();

        long started = System.nanoTime();
        var saved = returning(p10, "EMS", 0, true, "2026-06-01T10:15:00+08:00", 200);
        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(2000);
        assertThat(saved.path("reason").asInt()).isZero();
        assertThat(saved.path("returnTime").asText()).isEqualTo("2026-06-01T10:15:00+08:00");
        assertThat(saved.path("parcelStatus").asInt()).isEqualTo(3);
        assertThat(saved.path("occupied").asBoolean()).isFalse();
        assertThat(saved.path("reused").asBoolean()).isFalse();
        assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p10)).isEqualTo(3);
        assertThat(db.queryForObject("SELECT return_reason FROM parcel WHERE parcel_id=?", Integer.class, p10)).isZero();
        assertThat(db.queryForObject("SELECT return_time FROM parcel WHERE parcel_id=?", LocalDateTime.class, p10))
                .isEqualTo(LocalDateTime.parse("2026-06-01T10:15:00"));
        assertThat(count("pickup_record")).isZero();
        assertThat(count("parcel WHERE pickup_code='" + code(p10) + "' AND parcel_status=0")).isZero();
        assertThat(stored()).isZero();

        var retry = returning(p10, "EMS", 0, true, "2026-06-01T10:30:00+08:00", 200);
        assertThat(retry.path("parcelId").asText()).isEqualTo(saved.path("parcelId").asText());
        assertThat(retry.path("reason").asInt()).isZero();
        assertThat(retry.path("returnTime").asText()).isEqualTo("2026-06-01T10:15:00+08:00");
        assertThat(retry.path("parcelStatus").asInt()).isEqualTo(3);
        assertThat(retry.path("occupied").asBoolean()).isFalse();
        assertThat(retry.path("reused").asBoolean()).isTrue();
        assertThat(db.queryForObject("SELECT return_time FROM parcel WHERE parcel_id=?", LocalDateTime.class, p10))
                .isEqualTo(LocalDateTime.parse("2026-06-01T10:15:00"));
        assertThat(stored()).isZero();
    }

    @Test @DisplayName("TC-I02-02 承运商、原因和交接时间校验")
    void mismatchChecks() throws Exception {
        String p11 = create("TEST-I202", "13800000011", true);
        expireAt(p11, "2026-06-01 10:00");
        advance(600);
        refuse(staff, p11, "13800000011", 201);
        advance(3600);
        assertThat(stored()).isOne();

        var wrongCarrier = returning(p11, "京东物流", 1, true, "2026-06-01T10:30:00+08:00", 400);
        assertThat(wrongCarrier.path("code").asText()).isEqualTo("CARRIER_MISMATCH");
        assertThat(wrongCarrier.path("message").asText()).contains("承运商");
        var emptyReason = submit("parcels/" + p11 + "/return", returnBody("EMS", null, true,
                "2026-06-01T10:30:00+08:00"), staff, 400);
        assertThat(emptyReason.path("code").asText()).isEqualTo("INVALID_REASON");
        assertThat(emptyReason.path("message").asText()).isEqualTo("请选择超期或拒收！");
        var staleReason = returning(p11, "EMS", 0, true, "2026-06-01T10:30:00+08:00", 409);
        assertThat(staleReason.path("code").asText()).isEqualTo("REASON_MISMATCH");
        assertThat(staleReason.path("message").asText()).isEqualTo("退件依据不符，请刷新清单核对！");
        assertThat(count("pickup_record")).isZero();
        assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p11)).isZero();

        var beforeRequest = returning(p11, "EMS", 1, true, "2026-06-01T10:09:00+08:00", 400);
        assertThat(beforeRequest.path("code").asText()).isEqualTo("INVALID_RETURN_TIME");
        assertThat(beforeRequest.path("message").asText()).isEqualTo("请核对签收单上的实际交接时间！");
        var future = returning(p11, "EMS", 1, true, "2026-06-01T11:01:00+08:00", 400);
        assertThat(future.path("code").asText()).isEqualTo("INVALID_RETURN_TIME");
        assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p11)).isZero();
        assertThat(db.queryForObject("SELECT return_time FROM parcel WHERE parcel_id=?", Object.class, p11)).isNull();
        assertThat(db.queryForObject("SELECT is_occupying FROM parcel WHERE parcel_id=?", Boolean.class, p11)).isTrue();
        assertThat(stored()).isOne();
    }

    @Test @DisplayName("TC-I02-03 批量交接和盘点后重试")
    void batchAndRecount() throws Exception {
        String p12 = create("TEST-I212", "13800000012", true);
        String p13 = create("TEST-I213", "13800000013", false);
        String p14 = create("TEST-I214", "13800000014", true);
        expireAt(p12, "2026-06-01 09:00");
        expireAt(p14, "2026-06-01 09:00");
        db.update("UPDATE parcel SET is_occupying=false WHERE parcel_id=?", p12);
        db.update("UPDATE shelf_location SET stored_count=0 WHERE shelf_no='01' AND layer_no=2");
        refuse(staff, p13, "13800000013", 201);
        assertThat(stored()).isZero();

        var r12 = returning(p12, "EMS", 0, true, "2026-06-01T09:30:00+08:00", 200);
        assertThat(r12.path("parcelStatus").asInt()).isEqualTo(3);
        var r13 = returning(p13, "EMS", 1, true, "2026-06-01T10:00:00+08:00", 200);
        assertThat(r13.path("parcelStatus").asInt()).isEqualTo(3);
        var failed = returning(p14, "EMS", 0, true, "2026-06-01T09:50:00+08:00", 409);
        assertThat(failed.path("code").asText()).isEqualTo("COUNT_MISMATCH");
        assertThat(failed.path("message").asText()).isEqualTo("库位件数不符，请在盘点页按占用记录重算本层存量！");
        assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p14)).isZero();
        assertThat(db.queryForObject("SELECT return_time FROM parcel WHERE parcel_id=?", Object.class, p14)).isNull();
        assertThat(stored()).isZero();

        var recount = submit("shelf-locations/recount", Map.of("shelfNo", "01", "layerNo", 2), staff, 200);
        assertThat(recount.path("previousCount").asInt()).isZero();
        assertThat(recount.path("storedCount").asInt()).isOne();
        assertThat(stored()).isOne();
        var again12 = returning(p12, "EMS", 0, true, "2026-06-01T09:30:00+08:00", 200);
        assertThat(again12.path("reused").asBoolean()).isTrue();
        assertThat(again12.path("returnTime").asText()).isEqualTo("2026-06-01T09:30:00+08:00");
        var again13 = returning(p13, "EMS", 1, true, "2026-06-01T10:00:00+08:00", 200);
        assertThat(again13.path("reused").asBoolean()).isTrue();
        var done14 = returning(p14, "EMS", 0, true, "2026-06-01T09:50:00+08:00", 200);
        assertThat(done14.path("reused").asBoolean()).isFalse();
        assertThat(done14.path("parcelStatus").asInt()).isEqualTo(3);
        assertThat(stored()).isZero();
        assertThat(count("pickup_record")).isZero();
        assertThat(count("parcel WHERE parcel_id IN ('" + p12 + "','" + p13 + "','" + p14 + "') AND parcel_status=3")).isEqualTo(3);
    }

    @Test @DisplayName("TC-I02-04 与正常扫码并发")
    void pickupAndReturnExclusive() throws Exception {
        String u1 = register(MOBILE);
        String p15 = create("TEST-I215", MOBILE, true);
        expireAt(p15, "2026-06-01 09:00");
        assertThat(stored()).isOne();

        String photo = upload(p15);
        submit("pickups", Map.of("parcelId", p15, "pickupCode", code(p15), "identityCode", identity(u1),
                "matched", true, "photoRef", photo), kiosk, 201);
        assertThat(stored()).isZero();
        var rejected = returning(p15, "EMS", 0, true, "2026-06-01T09:30:00+08:00", 409);
        assertThat(rejected.path("code").asText()).isEqualTo("RETURN_AFTER_PICKUP");
        assertThat(rejected.path("message").asText()).isEqualTo("该包裹已出库，无法登记退回！");
        assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p15)).isEqualTo(2);
        assertThat(count("pickup_record WHERE parcel_id='" + p15 + "'")).isOne();
        assertThat(db.queryForObject("SELECT return_time FROM parcel WHERE parcel_id=?", Object.class, p15)).isNull();

        db.update("DELETE FROM pickup_record WHERE parcel_id=?", p15);
        db.update("UPDATE parcel SET parcel_status=0,is_occupying=true WHERE parcel_id=?", p15);
        db.update("UPDATE shelf_location SET stored_count=1 WHERE shelf_no='01' AND layer_no=2");
        var returned = returning(p15, "EMS", 0, true, "2026-06-01T09:30:00+08:00", 200);
        assertThat(returned.path("parcelStatus").asInt()).isEqualTo(3);
        assertThat(stored()).isZero();
        var stale = multipart("/api/parcels/" + p15 + "/pickup-photo")
                .file(new MockMultipartFile("photo", "现场.jpg", "image/jpeg", jpeg()));
        assertThat(request(stale, kiosk, 404).path("code").asText()).isEqualTo("NOT_PICKABLE");
        assertThat(submit("pickups", Map.of("parcelId", p15, "pickupCode", code(p15), "identityCode", identity(u1),
                "matched", true, "photoRef", photo), kiosk, 404).path("code").asText()).isEqualTo("NOT_PICKABLE");
        assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p15)).isEqualTo(3);
        assertThat(count("pickup_record")).isZero();
        assertThat(stored()).isZero();
    }

    @Test @DisplayName("TC-I02-05 历史查询和处理时长")
    void historyAndDuration() throws Exception {
        db.update("DELETE FROM auth_session");
        advance(-14400);
        staff = operator();
        String p16 = create("TEST-I216", "13800000016", true);
        String p17 = create("TEST-I217", "13800000017", true);
        expireAt(p16, "2026-06-01 07:00");
        expireAt(p17, "2026-06-01 08:00");
        advance(-5400);
        assertThat(refuse(staff, p17, "13800000017", 201).path("requestedTime").asText())
                .isEqualTo("2026-06-01T08:30:00+08:00");
        advance(0);
        returning(p16, "EMS", 0, true, "2026-06-01T09:00:00+08:00", 200);
        returning(p17, "EMS", 1, true, "2026-06-01T09:30:00+08:00", 200);
        String p18 = create("TEST-I217", "13800000018", true, true);
        String yesterday = create("TEST-I219", "13800000019", true);
        db.update("""
                UPDATE parcel SET inbound_time='2026-05-28 20:00',keep_hours=72,remind_time='2026-05-29 20:00',
                    expire_time='2026-05-31 20:00',shelved_time='2026-05-28 21:00',parcel_status=3,return_reason=0,
                    return_time='2026-05-31 23:59:59',is_occupying=false WHERE parcel_id=?
                """, yesterday);
        db.update("UPDATE shelf_location SET stored_count=stored_count-1 WHERE shelf_no='01' AND layer_no=2");

        var page1 = request(get("/api/returns?status=RETURNED&returnDate=2026-06-01&pageSize=1"), staff, 200);
        assertThat(page1.path("total").asInt()).isEqualTo(2);
        assertThat(page1.path("pendingCount").asInt()).isZero();
        assertThat(page1.path("returnedCount").asInt()).isEqualTo(2);
        assertThat(page1.path("overdueRatio").asDouble()).isEqualTo(0.5);
        assertThat(page1.path("refusalRatio").asDouble()).isEqualTo(0.5);
        assertThat(page1.path("meanSeconds").asDouble()).isEqualTo(5400);
        assertThat(page1.path("items").size()).isOne();
        assertThat(page1.at("/items/0/parcelId").asText()).isEqualTo(p17);
        var page2 = request(get("/api/returns?status=RETURNED&returnDate=2026-06-01&pageSize=1&page=2"), staff, 200);
        assertThat(page2.path("total").asInt()).isEqualTo(2);
        assertThat(page2.path("meanSeconds").asDouble()).isEqualTo(5400);
        assertThat(page2.path("overdueRatio").asDouble()).isEqualTo(0.5);
        assertThat(page2.at("/items/0/parcelId").asText()).isEqualTo(p16);

        var byWaybill = request(get("/api/returns?status=RETURNED&waybillNo=TEST-I217"), staff, 200);
        assertThat(byWaybill.path("total").asInt()).isOne();
        assertThat(byWaybill.at("/items/0/parcelId").asText()).isEqualTo(p17);
        assertThat(byWaybill.at("/items/0/reason").asInt()).isOne();
        assertThat(byWaybill.at("/items/0/returnTime").asText()).isEqualTo("2026-06-01T09:30:00+08:00");
        assertThat(byWaybill.at("/items/0/requestedTime").asText()).isEqualTo("2026-06-01T08:30:00+08:00");
        assertThat(byWaybill.at("/items/0/status").asText()).isEqualTo("RETURNED");
        assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p18)).isZero();
        assertThat(db.queryForObject("SELECT is_occupying FROM parcel WHERE parcel_id=?", Boolean.class, p18)).isTrue();
        assertThat(request(get("/api/returns?status=RETURNED&returnDate=2026-05-31"), staff, 200).path("total").asInt())
                .isOne();
        assertThat(request(get("/api/returns?status=RETURNED&waybillNo=TEST-I217&returnDate=2026-05-31"), staff, 200)
                .path("total").asInt()).isZero();
    }

    @Test @DisplayName("I02 供 F02 结案事务调用退回登记")
    void flowHandover() throws Exception {
        String p = create("TEST-I299", "13800000099", true);
        String investigating = create("TEST-I298", "13800000098", true);
        expireAt(p, "2026-06-01 09:00");
        expireAt(investigating, "2026-06-01 09:00");
        db.update("UPDATE parcel SET exception_type=0,exception_status=1,exception_record='调查中' WHERE parcel_id=?",
                investigating);
        assertThat(stored()).isEqualTo(2);
        var blocked = returning(investigating, "EMS", 0, true, "2026-06-01T09:30:00+08:00", 409);
        assertThat(blocked.path("code").asText()).isEqualTo("UNDER_INVESTIGATION");
        assertThat(blocked.path("message").asText()).isEqualTo("包裹正在调查，请先核实去向！");

        // F02 结案事务内调用：正在调查的包裹允许办理，事务失败时与结案一并回滚。
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            flow.handover(p, "OP01", 0, "EMS", LocalDateTime.parse("2026-06-01T09:30:00"));
            throw new IllegalStateException("模拟结案失败");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p)).isZero();
        assertThat(stored()).isEqualTo(2);

        tx.executeWithoutResult(status ->
                flow.handover(investigating, "OP01", 0, "EMS", LocalDateTime.parse("2026-06-01T09:30:00")));
        assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, investigating))
                .isEqualTo(3);
        tx.executeWithoutResult(status ->
                flow.handover(p, "OP01", 0, "EMS", LocalDateTime.parse("2026-06-01T09:30:00")));
        tx.executeWithoutResult(status ->
                flow.handover(p, "OP01", 0, "EMS", LocalDateTime.parse("2026-06-01T09:40:00")));
        assertThat(stored()).isZero();
        assertThat(db.queryForObject("SELECT return_time FROM parcel WHERE parcel_id=?", LocalDateTime.class, p))
                .isEqualTo(LocalDateTime.parse("2026-06-01T09:30:00"));
    }

    @Test @DisplayName("TC-I02-06 超期交接时间下限与提交失败")
    void boundaryAndFailure() throws Exception {
        String p19 = create("TEST-I206", "13800000019", true);
        expireAt(p19, "2026-06-01 10:00");
        advance(1800);
        assertThat(stored()).isOne();

        var boundary = returning(p19, "EMS", 0, true, "2026-06-01T10:00:00+08:00", 400);
        assertThat(boundary.path("code").asText()).isEqualTo("INVALID_RETURN_TIME");
        assertThat(boundary.path("message").asText()).isEqualTo("请核对签收单上的实际交接时间！");
        assertThat(db.queryForObject("SELECT return_reason FROM parcel WHERE parcel_id=?", Integer.class, p19)).isNull();
        assertThat(db.queryForObject("SELECT return_time FROM parcel WHERE parcel_id=?", Object.class, p19)).isNull();

        db.execute("ALTER TABLE parcel ADD CONSTRAINT test_fail CHECK (parcel_status <> 3) NOT VALID");
        try {
            var failed = returning(p19, "EMS", 0, true, "2026-06-01T10:00:01+08:00", 500);
            assertThat(failed.path("code").asText()).isEqualTo("RETURN_FAILED");
            assertThat(failed.path("message").asText()).isEqualTo("提交失败，请重试！");
            assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p19)).isZero();
            assertThat(db.queryForObject("SELECT is_occupying FROM parcel WHERE parcel_id=?", Boolean.class, p19)).isTrue();
            assertThat(db.queryForObject("SELECT pickup_code FROM parcel WHERE parcel_id=?", String.class, p19)).isNotNull();
            assertThat(db.queryForObject("SELECT return_time FROM parcel WHERE parcel_id=?", Object.class, p19)).isNull();
            assertThat(stored()).isOne();
        } finally {
            db.execute("ALTER TABLE parcel DROP CONSTRAINT test_fail");
        }
        var saved = returning(p19, "EMS", 0, true, "2026-06-01T10:00:01+08:00", 200);
        assertThat(saved.path("returnTime").asText()).isEqualTo("2026-06-01T10:00:01+08:00");
        assertThat(stored()).isZero();
        var ledger = request(get("/api/returns?status=RETURNED&returnDate=2026-06-01"), staff, 200);
        assertThat(ledger.path("returnedCount").asInt()).isOne();
        assertThat(ledger.path("meanSeconds").asDouble()).isEqualTo(1);
        assertThat(ledger.at("/items/0/returnTime").asText()).isEqualTo("2026-06-01T10:00:01+08:00");
    }
}
