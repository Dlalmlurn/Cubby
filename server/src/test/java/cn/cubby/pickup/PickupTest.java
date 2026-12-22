package cn.cubby.pickup;

import cn.cubby.AcceptanceTest;
import cn.cubby.common.BusinessException;
import cn.cubby.exception.ParcelFlow;
import com.fasterxml.jackson.databind.JsonNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class PickupTest extends AcceptanceTest {
    static final String MOBILE = "13800000001";
    @org.junit.jupiter.api.io.TempDir static Path directory;
    String staff;
    String kiosk;
    String counter;
    @Autowired ParcelFlow.Pickup flow;
    @Autowired TransactionTemplate tx;

    @DynamicPropertySource
    static void directory(DynamicPropertyRegistry registry) {
        registry.add("cubby.pickup.photo-directory", () -> directory.toString());
    }

    @BeforeEach
    void setup() throws Exception {
        db.update("INSERT INTO shelf_location(shelf_no,layer_no) VALUES ('01',1),('01',2)");
        Files.createDirectories(directory);
        try (var files = Files.list(directory)) {
            for (Path file : files.toList()) Files.deleteIfExists(file);
        }
        staff = operator();
        kiosk = device("KIOSK-01");
        counter = device("KIOSK-02");
    }

    String device(String id) throws Exception {
        if (!"KIOSK-01".equals(id))
            db.update("""
                    INSERT INTO device_credential(device_id,secret_hash)
                    SELECT ?,secret_hash FROM device_credential WHERE device_id='KIOSK-01' ON CONFLICT DO NOTHING
                    """, id);
        return submit("device-sessions", Map.of("deviceId", id, "credential", "device-test"), null, 200)
                .path("accessToken").asText();
    }

    String create(String bill, String mobile, int layer, boolean shelve) throws Exception {
        String id = submit("parcels", Map.of("waybillNo", bill, "carrierName", "EMS", "recipientMobile", mobile,
                "shelfNo", "01", "layerNo", layer, "packagingStatus", 0), staff, 201)
                .get("parcel").get("parcelId").asText();
        if (shelve) shelve(id, layer);
        return id;
    }

    String add(String bill, String mobile) throws Exception {
        return create(bill, mobile, 2, true);
    }

    void shelve(String id, int layer) throws Exception {
        submit("parcels/" + id + "/shelving", Map.of("actualShelfNo", "01", "actualLayerNo", layer), staff, 200);
    }

    String code(String id) {
        return db.queryForObject("SELECT pickup_code FROM parcel WHERE parcel_id=?", String.class, id);
    }

    int stored(int layer) {
        return db.queryForObject("SELECT stored_count FROM shelf_location WHERE shelf_no='01' AND layer_no=?", Integer.class, layer);
    }

    int count(String sql) {
        return db.queryForObject("SELECT count(*) FROM " + sql, Integer.class);
    }

    byte[] jpeg() throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpeg", out);
        return out.toByteArray();
    }

    String upload(String token, String parcelId, int status) throws Exception {
        var file = new MockMultipartFile("photo", "现场.jpg", "image/jpeg", jpeg());
        JsonNode result = request(multipart("/api/parcels/" + parcelId + "/pickup-photo").file(file), token, status);
        return result.isTextual() ? result.asText() : null;
    }

    String identity(String userToken) throws Exception {
        return request(post("/api/me/identity-code"), userToken, 200).path("identityCode").asText();
    }

    JsonNode lookup(String token, String pickupCode, int status) throws Exception {
        return submit("pickup-lookup", Map.of("pickupCode", pickupCode), token, status);
    }

    JsonNode pick(String token, String parcelId, String pickupCode, String identityCode, String photoRef, int status)
            throws Exception {
        return request(post("/api/pickups").contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("parcelId", parcelId, "pickupCode", pickupCode,
                        "identityCode", identityCode, "matched", true, "photoRef", photoRef))), token, status);
    }

    record Resp(int status, JsonNode body) {}

    Resp pickAny(String token, String parcelId, String pickupCode, String identityCode, String photoRef)
            throws Exception {
        var response = mvc.perform(post("/api/pickups").contentType("application/json")
                .header("Authorization", "Bearer " + token)
                .content(json.writeValueAsBytes(Map.of("parcelId", parcelId, "pickupCode", pickupCode,
                        "identityCode", identityCode, "matched", true, "photoRef", photoRef))))
                .andReturn().getResponse();
        return new Resp(response.getStatus(), json.readTree(response.getContentAsByteArray()));
    }

    void status(String url, String token, int expected) throws Exception {
        var response = mvc.perform(get(url).header("Authorization", "Bearer " + token)).andReturn().getResponse();
        assertThat(response.getStatus()).as("%s", response.getContentAsString()).isEqualTo(expected);
    }

    void rebind(String token, String newMobile) throws Exception {
        submit("verification-codes", Map.of("mobile", newMobile, "purpose", "REBIND"), token, 200);
        String value = lastSms.get();
        request(put("/api/me/mobile").contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("mobile", newMobile, "code", value))), token, 200);
    }

    String userId(String mobile) {
        return db.queryForObject("SELECT user_id FROM user_account WHERE mobile=?", String.class, mobile);
    }

    @Test @DisplayName("TC-B01-01 身份码失效后重扫")
    void identityRetry() throws Exception {
        String u1 = register(MOBILE);
        String p1 = add("TEST-B01-01", MOBILE);
        db.update("UPDATE parcel SET pickup_suffix='0042' WHERE parcel_id=?", p1);
        assertThat(stored(2)).isOne();
        String photo = upload(kiosk, p1, 200);
        assertThat(lookup(kiosk, "01-2-0042", 200).path("location").asText()).isEqualTo("01 号货架第 2 层");

        var rejected = pick(kiosk, p1, "01-2-0042", "INVALID", photo, 400);
        assertThat(rejected.path("code").asText()).isEqualTo("INVALID_IDENTITY_CODE");
        assertThat(stored(2)).isOne();
        assertThat(count("pickup_record")).isZero();
        assertThat(count("notice_message WHERE title='出库通知'")).isZero();
        verify(sms, never()).send(anyString(), contains("出库"));

        var saved = pick(kiosk, p1, "01-2-0042", identity(u1), photo, 201);
        assertThat(saved.path("parcelId").asText()).isEqualTo(p1);
        assertThat(saved.path("pickupId").asLong()).isPositive();
        assertThat(saved.path("method").asInt()).isZero();
        assertThat(saved.path("relation").asInt()).isZero();
        assertThat(saved.path("smsResult").asText()).isEqualTo("SENT");
        assertThat(saved.path("appResult").asText()).isEqualTo("RECORDED");
        assertThat(saved.path("confirmedLost").asBoolean()).isFalse();
        assertThat(saved.path("registerTime").asText()).isEqualTo("2026-06-01T10:00:00+08:00");
        assertThat(db.queryForObject("SELECT oper_id FROM pickup_record WHERE parcel_id=?", String.class, p1)).isNull();
        assertThat(count("notice_message WHERE recipient_id='" + userId(MOBILE) + "' AND title='出库通知' AND content LIKE '%本人取件%' AND content LIKE '%自助扫码%'")).isOne();
        verify(sms, times(1)).send(eq(MOBILE), contains("出库"));
        assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p1)).isEqualTo(2);
        assertThat(db.queryForObject("SELECT is_occupying FROM parcel WHERE parcel_id=?", Boolean.class, p1)).isFalse();
        assertThat(stored(2)).isZero();
        assertThat(Files.list(directory).filter(p -> p.getFileName().toString().matches("[0-9a-f-]{36}\\.(jpg|png)")).count()).isOne();
    }

    @Test @DisplayName("TC-B01-02 设备故障转柜台代取")
    void counterProxy() throws Exception {
        String u1 = register(MOBILE);
        String u2 = register("13800000002");
        String p2 = add("TEST-B2", MOBILE);
        String pickupCode = code(p2);

        // 自助机故障时学生不能代替柜台办理；终端也不能按运单查件。
        assertThat(submit("pickup-lookup", Map.of("pickupCode", pickupCode), u2, 403).path("code").asText())
                .isEqualTo("PICKUP_FORBIDDEN");
        assertThat(submit("pickup-lookup", Map.of("carrierName", "EMS", "waybillNo", "TEST-B2"), kiosk, 400)
                .path("code").asText()).isEqualTo("INVALID_LOOKUP");
        assertThat(count("pickup_record")).isZero();

        var target = submit("pickup-lookup", Map.of("carrierName", "EMS", "waybillNo", "TEST-B2"), staff, 200);
        assertThat(target.path("parcelId").asText()).isEqualTo(p2);
        assertThat(target.path("waybillTail").asText()).isEqualTo("T-B2");
        request(get("/api/parcels/" + p2 + "/label"), staff, 200);
        String photo = upload(staff, p2, 200);
        var saved = pick(staff, p2, pickupCode, identity(u2), photo, 201);
        assertThat(saved.path("method").asInt()).isOne();
        assertThat(saved.path("relation").asInt()).isOne();
        assertThat(db.queryForObject("SELECT picker_id FROM pickup_record WHERE parcel_id=?", String.class, p2))
                .isEqualTo(userId("13800000002"));
        assertThat(db.queryForObject("SELECT oper_id FROM pickup_record WHERE parcel_id=?", String.class, p2)).isEqualTo("OP01");
        assertThat(count("notice_message WHERE recipient_id='" + userId(MOBILE) + "' AND title='出库通知'")).isOne();
        assertThat(count("notice_message WHERE recipient_id='" + userId("13800000002") + "' AND title='出库通知'")).isZero();
        verify(sms, times(1)).send(eq(MOBILE), contains("出库"));
        verify(sms, never()).send(eq("13800000002"), contains("出库"));
        assertThat(stored(2)).isZero();
    }

    @Test @DisplayName("TC-B01-03 标签与面单不符及照片失败")
    void photoFailures() throws Exception {
        String u1 = register(MOBILE);
        String p3 = add("TEST-B01-03-1003", MOBILE);
        String p4 = add("TEST-B01-03-1004", MOBILE);
        assertThat(stored(2)).isEqualTo(2);
        var target = lookup(kiosk, code(p3), 200);
        assertThat(target.path("waybillTail").asText()).isEqualTo("1003");

        var mismatch = submit("pickups", Map.of("parcelId", p3, "pickupCode", code(p3), "identityCode", identity(u1),
                "matched", false, "photoRef", "invalid"), kiosk, 400);
        assertThat(mismatch.path("code").asText()).isEqualTo("PARCEL_MISMATCH");
        assertThat(count("pickup_record")).isZero();

        var broken = new MockMultipartFile("photo", "坏文件.jpg", "image/jpeg", new byte[]{1, 2, 3, 4, 5});
        request(multipart("/api/parcels/" + p3 + "/pickup-photo").file(broken), kiosk, 400);

        String ref3 = upload(kiosk, p3, 200);
        String ref4 = upload(kiosk, p4, 200);
        String id = identity(u1);
        // 跨件、跨终端、篡改签名均视为照片无效。
        assertThat(pick(kiosk, p4, code(p4), id, ref3, 400).path("code").asText()).isEqualTo("INVALID_PHOTO");
        assertThat(pick(counter, p4, code(p4), id, ref4, 400).path("code").asText()).isEqualTo("INVALID_PHOTO");
        String tampered = ref4.substring(0, ref4.length() - 1) + (ref4.endsWith("A") ? "B" : "A");
        assertThat(pick(kiosk, p4, code(p4), id, tampered, 400).path("code").asText()).isEqualTo("INVALID_PHOTO");

        assertThat(stored(2)).isEqualTo(2);
        assertThat(count("pickup_record")).isZero();
        assertThat(count("notice_message WHERE title='出库通知'")).isZero();
        verify(sms, never()).send(anyString(), contains("出库"));
    }

    @Test @DisplayName("TC-B01-04 未绑定收件人及号码换绑")
    void unboundAndRebind() throws Exception {
        String u5 = register("13800000005");
        String u6 = register("13800000006");
        String p5 = add("TEST-B01-05", "13800000007");
        String p6 = add("TEST-B01-06", "13800000006");
        // U6 换绑后原面单号码由 U5 占用，包裹绑定保持原账户。
        rebind(u6, "13800000008");
        advance(60);
        rebind(u5, "13800000006");
        when(sms.send(anyString(), anyString())).thenReturn(false);
        assertThat(db.queryForObject("SELECT recipient_id FROM parcel WHERE parcel_id=?", String.class, p6))
                .isEqualTo(userId("13800000008"));
        assertThat(db.queryForObject("SELECT recipient_id FROM parcel WHERE parcel_id=?", String.class, p5)).isNull();

        String photo5 = upload(staff, p5, 200);
        String photo6 = upload(staff, p6, 200);
        String valid = identity(u5);
        var r5 = pick(staff, p5, code(p5), valid, photo5, 201);
        var r6 = pick(staff, p6, code(p6), valid, photo6, 201);
        assertThat(r5.path("relation").asInt()).isOne();
        assertThat(r6.path("relation").asInt()).isOne();
        assertThat(r5.path("smsResult").asText()).isEqualTo("FAILED");
        assertThat(r6.path("smsResult").asText()).isEqualTo("FAILED");
        assertThat(r5.path("appResult").asText()).isEqualTo("SKIPPED");
        assertThat(r6.path("appResult").asText()).isEqualTo("RECORDED");
        assertThat(db.queryForObject("SELECT picker_id FROM pickup_record WHERE parcel_id=?", String.class, p5))
                .isEqualTo(userId("13800000006"));
        assertThat(count("notice_message WHERE recipient_id='" + userId("13800000008") + "' AND parcel_id='" + p6 + "' AND title='出库通知'")).isOne();
        assertThat(count("notice_message WHERE parcel_id='" + p5 + "' AND title='出库通知'")).isZero();
        verify(sms, times(1)).send(eq("13800000007"), contains("非本人代取"));
        verify(sms, times(1)).send(eq("13800000006"), contains("非本人代取"));
        assertThat(count("pickup_record")).isEqualTo(2);

        var retry = pick(staff, p6, code(p6), valid, photo6, 200);
        assertThat(retry.path("pickupId").asLong()).isEqualTo(r6.path("pickupId").asLong());
        assertThat(retry.path("registerTime").asText()).isEqualTo(r6.path("registerTime").asText());
        assertThat(retry.path("smsResult").asText()).isEqualTo("SKIPPED");
        assertThat(retry.path("appResult").asText()).isEqualTo("SKIPPED");
        verify(sms, times(2)).send(anyString(), contains("非本人代取"));
        assertThat(count("notice_message WHERE title='出库通知'")).isOne();
        assertThat(count("pickup_record")).isEqualTo(2);
        assertThat(stored(2)).isZero();
    }

    @Test @DisplayName("TC-B01-05 不可办理的包裹")
    void notPickable() throws Exception {
        String u1 = register(MOBILE);
        String p7 = create("TEST-B01-07", MOBILE, 2, false);
        String p8 = add("TEST-B01-08", MOBILE);
        db.update("INSERT INTO refusal_request(parcel_id,requested_time,request_source) VALUES (?,?,0)",
                p8, LocalDateTime.parse("2026-06-01T09:00:00"));
        String p9 = add("TEST-B01-09", MOBILE);
        db.update("UPDATE parcel SET exception_type=0,exception_status=1,exception_record='处理中' WHERE parcel_id=?", p9);
        String p10 = add("TEST-B01-10", MOBILE);
        db.update("UPDATE parcel SET parcel_status=3,is_occupying=false,return_reason=1,return_time=inbound_time WHERE parcel_id=?", p10);
        db.update("UPDATE shelf_location SET stored_count=(SELECT count(*) FROM parcel WHERE shelf_no='01' AND layer_no=2 AND is_occupying) WHERE shelf_no='01' AND layer_no=2");
        assertThat(stored(2)).isEqualTo(2);

        assertThat(lookup(kiosk, code(p7), 404).path("code").asText()).isEqualTo("NOT_PICKABLE");
        assertThat(lookup(kiosk, code(p8), 409).path("code").asText()).isEqualTo("PICKUP_BLOCKED");
        assertThat(lookup(kiosk, code(p9), 409).path("code").asText()).isEqualTo("PICKUP_BLOCKED");
        assertThat(lookup(kiosk, code(p10), 404).path("code").asText()).isEqualTo("NOT_PICKABLE");
        assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p7)).isZero();
        assertThat(stored(2)).isEqualTo(2);
        assertThat(count("pickup_record")).isZero();
        verify(sms, never()).send(anyString(), contains("出库"));
    }

    @Test @DisplayName("TC-B01-06 出库照片保存率及提交时身份码过期")
    void photoRateAndExpiry() throws Exception {
        String u1 = register(MOBILE);
        String p = add("TEST-B01-06", MOBILE);
        String saved = null;
        int success = 0;
        for (int i = 0; i < 99; i++) {
            String ref = upload(kiosk, p, 200);
            if (saved == null) saved = ref;
            if (ref != null && !ref.isBlank()) success++;
        }
        // 临时把照片目录换成同名文件，模拟一次存储失败。
        Path backup = directory.resolveSibling(directory.getFileName() + "-backup");
        Files.move(directory, backup);
        Files.write(directory, new byte[]{1});
        try {
            assertThat(upload(kiosk, p, 500)).isNull();
        } finally {
            Files.delete(directory);
            Files.move(backup, directory);
        }
        assertThat(success).isEqualTo(99);
        assertThat(success / 100.0).isGreaterThanOrEqualTo(0.99);
        assertThat(Files.list(directory).filter(f -> f.getFileName().toString().matches("[0-9a-f-]{36}\\.(jpg|png)")).count()).isEqualTo(99);

        advance(0);
        String expired = identity(u1);
        advance(60);
        var rejected = pick(kiosk, p, code(p), expired, saved, 400);
        assertThat(rejected.path("code").asText()).isEqualTo("INVALID_IDENTITY_CODE");
        assertThat(count("pickup_record")).isZero();
        assertThat(db.queryForObject("SELECT is_occupying FROM parcel WHERE parcel_id=?", Boolean.class, p)).isTrue();

        String refreshed = identity(u1);
        var ok = pick(kiosk, p, code(p), refreshed, saved, 201);
        assertThat(ok.path("relation").asInt()).isZero();
        assertThat(Files.list(directory).filter(f -> f.getFileName().toString().matches("[0-9a-f-]{36}\\.(jpg|png)")).count()).isEqualTo(99);
        assertThat(count("pickup_record")).isOne();
    }

    @Test @DisplayName("TC-B02-01 并发登记和旧请求重试")
    void concurrentAndReplay() throws Exception {
        String u1 = register(MOBILE);
        String p11 = add("TEST-B02-01", MOBILE);
        String pickupCode = code(p11);
        String photo1 = upload(kiosk, p11, 200);
        String photo2 = upload(counter, p11, 200);
        String valid = identity(u1);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        long winnerId = 0;
        try {
            var first = pool.submit(() -> { ready.countDown(); go.await(); return pickAny(kiosk, p11, pickupCode, valid, photo1); });
            var second = pool.submit(() -> { ready.countDown(); go.await(); return pickAny(counter, p11, pickupCode, valid, photo2); });
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            Resp a = first.get(20, TimeUnit.SECONDS);
            Resp b = second.get(20, TimeUnit.SECONDS);
            assertThat(List.of(a.status(), b.status())).containsExactlyInAnyOrder(200, 201);
            winnerId = a.body().path("pickupId").asLong();
            assertThat(winnerId).isPositive().isEqualTo(b.body().path("pickupId").asLong());
            assertThat(a.body().path("registerTime").asText()).isEqualTo(b.body().path("registerTime").asText());
            var loser = a.status() == 200 ? a : b;
            assertThat(loser.body().path("smsResult").asText()).isEqualTo("SKIPPED");
            assertThat(loser.body().path("appResult").asText()).isEqualTo("SKIPPED");
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("pickup_record")).isOne();
        assertThat(stored(2)).isZero();
        verify(sms, times(1)).send(eq(MOBILE), contains("出库"));
        assertThat(count("notice_message WHERE parcel_id='" + p11 + "' AND title='出库通知'")).isOne();

        // 原编号复用后重放旧请求，仍返回 P11 原回执。
        String p12 = add("TEST-B02-01B", MOBILE);
        assertThat(code(p12)).isEqualTo(pickupCode);
        assertThat(stored(2)).isOne();
        var replay = pick(kiosk, p11, pickupCode, identity(u1), photo1, 200);
        assertThat(replay.path("pickupId").asLong()).isEqualTo(winnerId);
        assertThat(replay.path("method").asInt()).isZero();
        assertThat(replay.path("relation").asInt()).isZero();
        assertThat(replay.path("smsResult").asText()).isEqualTo("SKIPPED");
        assertThat(replay.path("appResult").asText()).isEqualTo("SKIPPED");
        assertThat(db.queryForObject("SELECT pickup_id FROM pickup_record WHERE parcel_id=?", Long.class, p11)).isEqualTo(winnerId);
        assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p12)).isZero();
        assertThat(db.queryForObject("SELECT is_occupying FROM parcel WHERE parcel_id=?", Boolean.class, p12)).isTrue();
        assertThat(stored(2)).isOne();
        verify(sms, times(1)).send(anyString(), contains("出库"));
        assertThat(count("notice_message WHERE parcel_id='" + p11 + "' AND title='出库通知'")).isOne();
        assertThat(count("notice_message WHERE parcel_id='" + p12 + "' AND title='出库通知'")).isZero();
    }

    @Test @DisplayName("TC-B02-02 库存不符与出库消息写入失败")
    void stockMismatchAndRollback() throws Exception {
        String u1 = register(MOBILE);
        String p13 = add("TEST-B02-02", MOBILE);
        db.update("UPDATE shelf_location SET stored_count=2 WHERE shelf_no='01' AND layer_no=2");
        String valid = identity(u1);
        String photoK = upload(kiosk, p13, 200);
        String photoS = upload(staff, p13, 200);

        var kioskResult = pickAny(kiosk, p13, code(p13), valid, photoK);
        assertThat(kioskResult.status()).isEqualTo(409);
        assertThat(kioskResult.body().path("code").asText()).isEqualTo("KIOSK_COUNT_MISMATCH");
        var counterResult = pickAny(staff, p13, code(p13), valid, photoS);
        assertThat(counterResult.status()).isEqualTo(409);
        assertThat(counterResult.body().path("code").asText()).isEqualTo("COUNT_MISMATCH");
        assertThat(stored(2)).isEqualTo(2);
        assertThat(count("pickup_record")).isZero();

        var recount = submit("shelf-locations/recount", Map.of("shelfNo", "01", "layerNo", 2), staff, 200);
        assertThat(recount.path("previousCount").asInt()).isEqualTo(2);
        assertThat(recount.path("storedCount").asInt()).isOne();
        assertThat(recount.path("operId").asText()).isEqualTo("OP01");
        assertThat(stored(2)).isOne();
        assertThat(db.queryForObject("SELECT is_occupying FROM parcel WHERE parcel_id=?", Boolean.class, p13)).isTrue();

        db.execute("ALTER TABLE notice_message ADD CONSTRAINT test_fail CHECK(false) NOT VALID");
        try {
            var failed = pickAny(staff, p13, code(p13), valid, photoS);
            assertThat(failed.status()).isEqualTo(500);
            assertThat(failed.body().path("code").asText()).isEqualTo("PICKUP_FAILED");
            assertThat(stored(2)).isOne();
            assertThat(count("pickup_record")).isZero();
            assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p13)).isZero();
            assertThat(db.queryForObject("SELECT is_occupying FROM parcel WHERE parcel_id=?", Boolean.class, p13)).isTrue();
            verify(sms, never()).send(anyString(), contains("出库"));
        } finally {
            db.execute("ALTER TABLE notice_message DROP CONSTRAINT test_fail");
        }
        var ok = pick(staff, p13, code(p13), identity(u1), photoS, 201);
        assertThat(ok.path("smsResult").asText()).isEqualTo("SENT");
        assertThat(count("pickup_record")).isOne();
        verify(sms, times(1)).send(eq(MOBILE), contains("出库"));
    }

    @Test @DisplayName("TC-B02-03 已移架件取走")
    void movedParcel() throws Exception {
        String u1 = register(MOBILE);
        String p14 = add("TEST-B02-03", MOBILE);
        add("TEST-B02-03A", MOBILE);
        add("TEST-B02-03B", MOBILE);
        assertThat(stored(2)).isEqualTo(3);
        // 模拟 C01 移入超期区：保留原层关联和取件码，清除占用并扣减一次。
        db.update("UPDATE parcel SET is_occupying=false WHERE parcel_id=?", p14);
        db.update("UPDATE shelf_location SET stored_count=stored_count-1 WHERE shelf_no='01' AND layer_no=2");
        assertThat(stored(2)).isEqualTo(2);
        String pickupCode = code(p14);

        var target = lookup(kiosk, pickupCode, 200);
        assertThat(target.path("location").asText()).isEqualTo("超期区");
        String photo = upload(kiosk, p14, 200);
        var saved = pick(kiosk, p14, pickupCode, identity(u1), photo, 201);
        assertThat(saved.path("method").asInt()).isZero();
        assertThat(db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, p14)).isEqualTo(2);
        assertThat(stored(2)).isEqualTo(2);
        assertThat(count("parcel WHERE pickup_code='" + pickupCode + "' AND parcel_status=0")).isZero();
    }

    @Test @DisplayName("B02 方式 3 补登与确认丢失由 C02、F02 共用")
    void supplement() throws Exception {
        String u1 = register(MOBILE);
        String bound = add("TEST-B02-11", MOBILE);
        String other = add("TEST-B02-12", MOBILE);
        String id = userId(MOBILE);

        tx.executeWithoutResult(status -> flow.supplement(bound, "OP01", id, 0, false, "现场核实已取走"));
        assertThat(count("pickup_record WHERE pickup_method=3 AND oper_id='OP01' AND photo_ref IS NULL"
                + " AND picker_id='" + id + "' AND picker_relation=0")).isOne();
        assertThat(stored(2)).isOne();
        assertThat(count("notice_message WHERE title='出库通知' AND content LIKE '%工作人员补登%' AND content LIKE '%本人取件%'")).isOne();
        verify(sms, times(1)).send(eq(MOBILE), contains("工作人员补登"));

        assertThatThrownBy(() -> tx.executeWithoutResult(status ->
                flow.supplement(bound, "OP01", null, null, true, "重复结案"))).isInstanceOf(BusinessException.class);
        assertThat(count("pickup_record")).isOne();
        assertThat(stored(2)).isOne();

        tx.executeWithoutResult(status -> {
            // F02 结案事务内先写 LOST 办结日志，再调用 B02 补登。
            db.update("""
                    INSERT INTO exception_event(parcel_id,event_time,source,action,oper_id,exception_type,text,pending,handling)
                    VALUES (?,?,'STAFF','CLOSE','OP01',0,'确认丢失','NONE','LOST')
                    """, other, LocalDateTime.now(clock).withNano(0));
            flow.supplement(other, "OP01", null, null, true, "确认丢失");
        });
        assertThat(count("pickup_record WHERE pickup_method=3 AND picker_id IS NULL AND picker_relation IS NULL"
                + " AND parcel_id='" + other + "'")).isOne();
        assertThat(stored(2)).isZero();
        assertThat(count("notice_message WHERE parcel_id='" + other + "' AND title='出库通知' AND content LIKE '%确认丢失%'")).isOne();
        verify(sms, times(1)).send(eq(MOBILE), contains("确认丢失"));
        assertThat(request(get("/api/parcels/" + other + "/pickup"), staff, 200).path("confirmedLost").asBoolean()).isTrue();
        var ledger = request(get("/api/pickups"), staff, 200);
        assertThat(ledger.path("total").asInt()).isEqualTo(2);
        assertThat(ledger.path("pickedUpCount").asInt()).isOne();
        assertThat(ledger.path("supplementCount").asInt()).isOne();
        assertThat(ledger.path("unknownCount").asInt()).isZero();
        assertThat(request(get("/api/pickups?relation=0"), staff, 200).path("total").asInt()).isOne();
    }

    @Test @DisplayName("TC-B02-04 出库台账和本人权限")
    void ledgerAndOwnership() throws Exception {
        String u1 = register("13800000001");
        String u2 = register("13800000002");
        String u3 = register("13800000003");
        String u1Id = userId("13800000001");
        String u2Id = userId("13800000002");
        // 当日方式 0 本人
        String p1 = add("TEST-B02-04-1", "13800000001");
        String photo1 = upload(kiosk, p1, 200);
        var r1 = pick(kiosk, p1, code(p1), identity(u1), photo1, 201);
        // 当日方式 1 非本人（收件人 U2，取件人 U3）
        String p2 = add("TEST-B02-04-2", "13800000002");
        String photo2 = upload(staff, p2, 200);
        var r2 = pick(staff, p2, code(p2), identity(u3), photo2, 201);
        assertThat(r2.path("relation").asInt()).isOne();
        // 当日方式 3 关系未知
        String p3 = add("TEST-B02-04-3", "13800000002");
        db.update("INSERT INTO pickup_record(parcel_id,pickup_method,oper_id,register_time) VALUES (?,3,'OP01','2026-06-01 09:00:00')", p3);
        db.update("UPDATE parcel SET parcel_status=2,is_occupying=false WHERE parcel_id=?", p3);
        db.update("UPDATE shelf_location SET stored_count=stored_count-1 WHERE shelf_no='01' AND layer_no=2");
        // 昨日 23:59:59 一件，与 U1 无关
        String p4 = add("TEST-B02-04-4", "13800000002");
        db.update("INSERT INTO pickup_record(parcel_id,picker_id,pickup_method,photo_ref,picker_relation,register_time) VALUES (?,?,0,'legacy.jpg',0,'2026-05-31 23:59:59')", p4, u2Id);
        db.update("UPDATE parcel SET parcel_status=2,is_occupying=false WHERE parcel_id=?", p4);
        db.update("UPDATE shelf_location SET stored_count=stored_count-1 WHERE shelf_no='01' AND layer_no=2");

        var today = request(get("/api/pickups?date=2026-06-01&carrierName=EMS&pageSize=1"), staff, 200);
        assertThat(today.path("total").asInt()).isEqualTo(3);
        assertThat(today.path("items").size()).isOne();
        assertThat(today.path("pickedUpCount").asInt()).isEqualTo(3);
        assertThat(today.path("unknownCount").asInt()).isOne();
        assertThat(today.path("supplementCount").asInt()).isOne();
        assertThat(today.path("selfRatio").asDouble()).isEqualTo(.5);
        assertThat(today.path("proxyRatio").asDouble()).isEqualTo(.5);
        assertThat(today.path("kioskRatio").asDouble()).isEqualTo(.5);
        assertThat(today.path("counterRatio").asDouble()).isEqualTo(.5);
        assertThat(today.path("page").asInt()).isOne();
        assertThat(today.path("pageSize").asInt()).isOne();

        var second = request(get("/api/pickups?date=2026-06-01&carrierName=EMS&pageSize=1&page=2"), staff, 200);
        assertThat(second.path("total").asInt()).isEqualTo(3);
        assertThat(second.path("items").size()).isOne();
        assertThat(second.path("pickedUpCount").asInt()).isEqualTo(3);

        var proxy = request(get("/api/pickups?date=2026-06-01&carrierName=EMS&relation=1"), staff, 200);
        assertThat(proxy.path("total").asInt()).isOne();
        assertThat(proxy.at("/items/0/parcelId").asText()).isEqualTo(p2);
        assertThat(proxy.at("/items/0/method").asInt()).isOne();
        assertThat(proxy.at("/items/0/relation").asInt()).isOne();

        var detail = request(get("/api/parcels/" + p2 + "/pickup"), staff, 200);
        assertThat(detail.path("photoRef").asText()).isEqualTo(photo2);
        assertThat(detail.path("method").asInt()).isOne();
        assertThat(detail.path("operId").asText()).isEqualTo("OP01");
        assertThat(detail.path("confirmedLost").asBoolean()).isFalse();
        status("/api/parcels/" + p2 + "/exceptions/photos/" + detail.path("photoRef").asText(), staff, 200);

        var defaultDay = request(get("/api/pickups?pageSize=10"), staff, 200);
        assertThat(defaultDay.path("total").asInt()).isEqualTo(3);
        assertThat(request(get("/api/pickups?page=0"), staff, 400).path("code").asText()).isEqualTo("INVALID_QUERY");
        assertThat(request(get("/api/pickups?carrierName=%E6%9C%AA%E7%9F%A5"), staff, 400).path("code").asText())
                .isEqualTo("INVALID_QUERY");
        assertThat(request(get("/api/pickups?method=2"), staff, 400).path("code").asText()).isEqualTo("INVALID_QUERY");
        assertThat(submit("pickups", Map.of("parcelId", p1, "pickupCode", code(p1), "identityCode", "x",
                "matched", true, "photoRef", "x"), u1, 403).path("code").asText()).isEqualTo("PICKUP_FORBIDDEN");

        var mine = request(get("/api/me/pickups"), u1, 200);
        assertThat(mine.path("total").asInt()).isOne();
        assertThat(mine.at("/items/0/parcel/parcelId").asText()).isEqualTo(p1);
        assertThat(mine.at("/items/0").has("photoRef")).isFalse();
        request(get("/api/me/pickups/" + r2.path("pickupId").asText()), u1, 404);
    }
}
