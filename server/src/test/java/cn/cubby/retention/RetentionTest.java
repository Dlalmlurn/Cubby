package cn.cubby.retention;

import cn.cubby.AcceptanceTest;
import cn.cubby.common.JobSchedule;
import com.fasterxml.jackson.databind.JsonNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class RetentionTest extends AcceptanceTest {
    @TempDir static Path directory;
    @Autowired ApplicationEventPublisher events;
    @Autowired TransactionTemplate tx;

    @DynamicPropertySource
    static void photos(DynamicPropertyRegistry registry) {
        registry.add("cubby.pickup.photo-directory", () -> directory.toString());
    }

    String staff;

    @BeforeEach
    void login() throws Exception {
        staff = operator();
    }

    // ---- 预置数据直接写库 ----

    void shelf(String shelfNo, int layerNo, int stored) {
        db.update("INSERT INTO shelf_location(shelf_no,layer_no,stored_count) VALUES (?,?,?)",
                shelfNo, layerNo, stored);
    }

    void parcel(String id, String mobile, String recipient, String shelfNo, int layerNo, String suffix,
                LocalDateTime inbound, int keepHours, LocalDateTime remind, LocalDateTime shelved,
                boolean occupying) {
        db.update("""
                INSERT INTO parcel(parcel_id,carrier_name,waybill_no,recipient_mobile,recipient_id,shelf_no,layer_no,
                  packaging_status,pickup_suffix,inbound_time,keep_hours,expire_time,remind_time,inbound_oper_id,
                  shelved_time,is_occupying)
                VALUES (?,'EMS',?,?,?,?,?,0,?,?,?,?,?,'OP01',?,?)
                """, id, "WB-" + id, mobile, recipient, shelfNo, layerNo, suffix, inbound, keepHours,
                inbound.plusHours(keepHours), remind, shelved, occupying);
    }

    int count(String from) {
        return db.queryForObject("SELECT count(*) FROM " + from, Integer.class);
    }

    int stock(String shelfNo, int layerNo) {
        return db.queryForObject("SELECT stored_count FROM shelf_location WHERE shelf_no=? AND layer_no=?",
                Integer.class, shelfNo, layerNo);
    }

    boolean occupying(String parcelId) {
        return db.queryForObject("SELECT is_occupying FROM parcel WHERE parcel_id=?", Boolean.class, parcelId);
    }

    int status(String parcelId) {
        return db.queryForObject("SELECT parcel_status FROM parcel WHERE parcel_id=?", Integer.class, parcelId);
    }

    void scan() {
        events.publishEvent(new JobSchedule.RetentionScan());
    }

    JsonNode ledger(String query, String token, int expected) throws Exception {
        return request(get("/api/retention/parcels" + query), token, expected);
    }

    JsonNode reminder(String parcelId, String token, int expected) throws Exception {
        return submit("parcels/" + parcelId + "/retention-reminder", Map.of(), token, expected);
    }

    JsonNode move(String parcelId, boolean confirmed, String token, int expected) throws Exception {
        return submit("parcels/" + parcelId + "/overdue-move", Map.of("confirmed", confirmed), token, expected);
    }

    JsonNode review(String parcelId, Map<String, Object> body, String token, int expected) throws Exception {
        return submit("parcels/" + parcelId + "/supplemental-pickup", body, token, expected);
    }

    // ---- TC-C01 ----

    @Test @DisplayName("TC-C01-01 提醒窗口的两个端点")
    void reminderWindow() throws Exception {
        shelf("01", 1, 3);
        LocalDateTime in = LocalDateTime.of(2026, 5, 31, 10, 0);
        parcel("P1", "13800000001", null, "01", 1, "0001", in, 48, in.plusHours(24), in, true);
        parcel("P2", "13800000002", null, "01", 1, "0002", in, 48, in.plusHours(25), in, true);
        parcel("P3", "13800000003", null, "01", 1, "0003", in, 48, in.plusHours(48), in, true);
        clearInvocations(sms);

        advance(0);
        scan();
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(sms, times(1)).send(eq("13800000001"), text.capture());
        assertThat(text.getValue()).contains("01-1-0001", "01 号货架第 1 层", "2026-06-02 10:00:00");
        assertThat(ledger("?category=OVERDUE&shelfNo=01", staff, 200).path("total").asInt()).isZero();
        assertThat(ledger("?category=RETENTION&shelfNo=01", staff, 200).path("total").asInt()).isOne();
        assertThat(count("retention_sms WHERE sent_time IS NOT NULL")).isOne();

        advance(86400);
        staff = operator();
        scan();
        verify(sms, times(1)).send(eq("13800000001"), anyString());
        verify(sms, times(1)).send(eq("13800000002"), contains("01-1-0002"));
        verify(sms, times(1)).send(eq("13800000003"), contains("01-1-0003"));
        verify(sms, times(3)).send(anyString(), anyString());
        var stillCurrent = ledger("?category=RETENTION&shelfNo=01", staff, 200);
        assertThat(stillCurrent.path("total").asInt()).isEqualTo(3);
        assertThat(stillCurrent.path("pendingCount").asInt()).isZero();
        assertThat(stillCurrent.path("remindedCount").asInt()).isEqualTo(3);
        assertThat(ledger("?category=OVERDUE&shelfNo=01", staff, 200).path("total").asInt()).isZero();

        advance(86401);
        scan();
        verify(sms, times(3)).send(anyString(), anyString());
        var overdue = ledger("?category=OVERDUE&shelfNo=01", staff, 200);
        assertThat(overdue.path("total").asInt()).isEqualTo(3);
        for (JsonNode row : overdue.path("items")) {
            assertThat(row.path("location").asText()).isEqualTo("01 号货架第 1 层");
            assertThat(row.path("occupied").asBoolean()).isTrue();
            assertThat(row.path("pickupCode").asText()).startsWith("01-1-");
        }
        assertThat(stock("01", 1)).isEqualTo(3);
        assertThat(count("parcel WHERE is_occupying")).isEqualTo(3);
    }

    @Test @DisplayName("TC-C01-02 分批复核与资格变化")
    void batchAndEligibility() throws Exception {
        shelf("01", 1, 102);
        LocalDateTime in = LocalDateTime.of(2026, 5, 30, 10, 0);
        LocalDateTime remind = LocalDateTime.of(2026, 5, 31, 10, 0);
        for (int i = 1; i <= 102; i++) {
            parcel(String.format("P%03d", i), String.format("1390000%04d", i), null, "01", 1,
                    String.format("%04d", i), in, 96, remind, in, true);
        }
        clearInvocations(sms);
        AtomicBoolean picked = new AtomicBoolean();
        doAnswer(invocation -> {
            if (picked.compareAndSet(false, true)) {
                db.update("UPDATE parcel SET parcel_status=2,is_occupying=false WHERE parcel_id='P101'");
                db.update("UPDATE shelf_location SET stored_count=stored_count-1 WHERE shelf_no='01' AND layer_no=1");
            }
            lastSms.set(invocation.getArgument(1));
            return true;
        }).when(sms).send(anyString(), anyString());

        advance(0);
        scan();
        assertThat(count("retention_sms")).isEqualTo(101);
        assertThat(count("retention_sms WHERE sent_time IS NOT NULL")).isEqualTo(101);
        assertThat(count("retention_sms WHERE parcel_id='P101'")).isZero();
        assertThat(count("retention_sms WHERE parcel_id='P102' AND sent_time IS NOT NULL")).isOne();
        verify(sms, times(101)).send(anyString(), anyString());

        advance(300);
        scan();
        verify(sms, times(101)).send(anyString(), anyString());
        assertThat(count("retention_sms")).isEqualTo(101);

        parcel("U001", "13900000101", null, "01", 1, "0201", in, 96, remind, null, false);
        parcel("U002", "13900000102", null, "01", 1, "0202", in, 96, remind, in, true);
        db.update("UPDATE parcel SET parcel_status=3,return_reason=0,return_time=?,is_occupying=false WHERE parcel_id='U002'",
                LocalDateTime.of(2026, 5, 31, 12, 0));
        parcel("U003", "13900000103", null, "01", 1, "0203", in, 96, remind, in, true);
        db.update("INSERT INTO refusal_request(parcel_id,requested_time,request_source) VALUES ('U003',?,0)",
                LocalDateTime.of(2026, 5, 31, 10, 0));
        parcel("U004", "13900000104", null, "01", 1, "0204", in, 96, remind, in, true);
        db.update("UPDATE parcel SET exception_type=3,exception_status=0,exception_record='待调查' WHERE parcel_id='U004'");
        db.update("UPDATE shelf_location SET stored_count=103 WHERE shelf_no='01' AND layer_no=1");

        scan();
        verify(sms, times(101)).send(anyString(), anyString());
        assertThat(count("retention_sms")).isEqualTo(101);
        for (String id : new String[]{"U001", "U002", "U003", "U004"}) {
            assertThat(count("retention_sms WHERE parcel_id='" + id + "'")).as(id).isZero();
        }
        assertThat(move("U001", true, staff, 404).path("code").asText()).isEqualTo("PARCEL_NOT_READY");
        assertThat(move("U002", true, staff, 404).path("code").asText()).isEqualTo("PARCEL_NOT_READY");
        assertThat(move("U003", true, staff, 409).path("code").asText()).isEqualTo("RETENTION_BLOCKED");
        assertThat(move("U004", true, staff, 409).path("code").asText()).isEqualTo("RETENTION_BLOCKED");
        assertThat(stock("01", 1)).isEqualTo(103);
        assertThat(occupying("U003")).isTrue();
        assertThat(occupying("U004")).isTrue();
    }

    @Test @DisplayName("TC-C01-03 自动催领失败后人工催领")
    void automaticFailureAndManualReminder() throws Exception {
        shelf("01", 1, 2);
        LocalDateTime in = LocalDateTime.of(2026, 5, 31, 10, 0);
        LocalDateTime remind = LocalDateTime.of(2026, 6, 1, 10, 0);
        parcel("P4", "13800000004", null, "01", 1, "0004", in, 48, remind, in, true);
        parcel("P5", "13800000005", null, "01", 1, "0005", in, 48, remind, in, true);
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger success = new AtomicInteger();
        doAnswer(invocation -> {
            calls.incrementAndGet();
            String mobile = invocation.getArgument(0);
            if ("13800000004".equals(mobile)) throw new IllegalStateException("模拟短信调用异常");
            if ("13800000005".equals(mobile)) {
                Thread.sleep(5000);
                return true;
            }
            success.incrementAndGet();
            return true;
        }).when(sms).send(anyString(), anyString());

        advance(0);
        scan();
        advance(300);
        scan();
        assertThat(calls.get()).isEqualTo(2);
        assertThat(success.get()).isZero();
        assertThat(count("retention_sms WHERE first_attempt_time IS NOT NULL AND sent_time IS NULL")).isEqualTo(2);
        assertThat(stock("01", 1)).isEqualTo(2);
        assertThat(count("parcel WHERE is_occupying")).isEqualTo(2);

        doAnswer(invocation -> {
            calls.incrementAndGet();
            success.incrementAndGet();
            lastSms.set(invocation.getArgument(1));
            return true;
        }).when(sms).send(anyString(), anyString());
        var first4 = reminder("P4", staff, 200);
        assertThat(first4.path("reused").asBoolean()).isFalse();
        assertThat(first4.path("smsResult").asText()).isEqualTo("SENT");
        assertThat(first4.path("sentTime").isNull()).isFalse();
        var first5 = reminder("P5", staff, 200);
        assertThat(first5.path("reused").asBoolean()).isFalse();
        assertThat(first5.path("smsResult").asText()).isEqualTo("SENT");
        assertThat(first5.path("sentTime").isNull()).isFalse();
        var repeated = reminder("P4", staff, 200);
        assertThat(repeated.path("reused").asBoolean()).isTrue();
        assertThat(repeated.path("smsResult").asText()).isEqualTo("SKIPPED");
        assertThat(repeated.path("sentTime").asText()).isEqualTo(first4.path("sentTime").asText());
        assertThat(repeated.path("remindTime").asText()).isEqualTo(first4.path("remindTime").asText());
        assertThat(calls.get()).isEqualTo(4);
        assertThat(success.get()).isEqualTo(2);
        assertThat((double) success.get() / calls.get()).isEqualTo(0.5);
        assertThat(count("retention_sms WHERE sent_time IS NOT NULL")).isEqualTo(2);

        advance(300);
        scan();
        assertThat(calls.get()).isEqualTo(4);
        assertThat(count("retention_sms")).isEqualTo(2);
    }

    @Test @DisplayName("TC-C01-03 人工催领区分发送失败与成功时间保存失败")
    void manualReminderFailures() throws Exception {
        shelf("01", 1, 1);
        LocalDateTime in = LocalDateTime.of(2026, 5, 31, 10, 0);
        parcel("P4", "13800000004", null, "01", 1, "0004", in, 48, in.plusHours(24), in, true);
        doReturn(false, true).when(sms).send(anyString(), anyString());
        assertThat(reminder("P4", staff, 502).path("code").asText()).isEqualTo("SMS_FAILED");
        db.execute("ALTER TABLE retention_sms ADD CONSTRAINT test_sent CHECK (sent_time IS NULL)");
        try {
            assertThat(reminder("P4", staff, 500).path("code").asText()).isEqualTo("SMS_SAVE_FAILED");
        } finally {
            db.execute("ALTER TABLE retention_sms DROP CONSTRAINT test_sent");
        }
        assertThat(count("retention_sms WHERE sent_time IS NULL")).isOne();
        scan();
        verify(sms, times(2)).send(anyString(), anyString());
    }

    @Test @DisplayName("TC-C01-04 超期移架和盘点")
    void overdueMoveAndRecount() throws Exception {
        shelf("01", 1, 1);
        shelf("01", 2, 0);
        LocalDateTime in = LocalDateTime.of(2026, 5, 30, 9, 59, 59);
        LocalDateTime remind = in.plusHours(24);
        parcel("P7", "13800000007", null, "01", 1, "0007", in, 48, remind, in, true);
        parcel("P8", "13800000008", null, "01", 2, "0008", in, 48, remind, in, true);
        advance(0);

        var list = ledger("?category=OVERDUE&shelfNo=01", staff, 200);
        assertThat(list.path("total").asInt()).isEqualTo(2);
        assertThat(list.path("overdueOnShelf").asInt()).isEqualTo(2);
        assertThat(stock("01", 1)).isOne();
        assertThat(stock("01", 2)).isZero();

        var moved7 = move("P7", true, staff, 200);
        assertThat(moved7.path("parcelId").asText()).isEqualTo("P7");
        assertThat(moved7.path("location").asText()).isEqualTo("超期区");
        assertThat(moved7.path("occupied").asBoolean()).isFalse();
        assertThat(moved7.path("storedCount").asInt()).isZero();
        assertThat(moved7.path("reused").asBoolean()).isFalse();
        assertThat(stock("01", 1)).isZero();
        var mismatch = move("P8", true, staff, 409);
        assertThat(mismatch.path("code").asText()).isEqualTo("COUNT_MISMATCH");
        assertThat(mismatch.path("message").asText()).isEqualTo("库位件数不符，请在盘点页按占用记录重算本层存量！");
        assertThat(occupying("P8")).isTrue();
        assertThat(stock("01", 2)).isZero();

        var again = move("P7", true, staff, 200);
        assertThat(again.path("location").asText()).isEqualTo("超期区");
        assertThat(again.path("occupied").asBoolean()).isFalse();
        assertThat(again.path("storedCount").asInt()).isZero();
        assertThat(again.path("reused").asBoolean()).isTrue();
        var moved = ledger("?category=MOVED&shelfNo=01", staff, 200);
        assertThat(moved.path("total").asInt()).isOne();
        assertThat(moved.at("/items/0/parcelId").asText()).isEqualTo("P7");
        assertThat(moved.at("/items/0/location").asText()).isEqualTo("超期区");
        assertThat(moved.at("/items/0/pickupCode").asText()).isEqualTo("01-1-0007");
        assertThat(status("P7")).isZero();
        assertThat(stock("01", 1)).isZero();

        var recount = submit("shelf-locations/recount", Map.of("shelfNo", "01", "layerNo", 2), staff, 200);
        assertThat(recount.path("previousCount").asInt()).isZero();
        assertThat(recount.path("storedCount").asInt()).isOne();
        assertThat(stock("01", 2)).isOne();
        var moved8 = move("P8", true, staff, 200);
        assertThat(moved8.path("location").asText()).isEqualTo("超期区");
        assertThat(moved8.path("occupied").asBoolean()).isFalse();
        assertThat(moved8.path("storedCount").asInt()).isZero();
        assertThat(moved8.path("reused").asBoolean()).isFalse();
        assertThat(stock("01", 2)).isZero();
        assertThat(occupying("P8")).isFalse();
        assertThat(status("P8")).isZero();
        assertThat(ledger("?category=MOVED&shelfNo=01", staff, 200).path("total").asInt()).isEqualTo(2);
    }

    @Test @DisplayName("TC-C01-05 筛选、导出和补登统计")
    void ledgerFilterExportAndStats() throws Exception {
        shelf("01", 1, 3);
        shelf("02", 1, 1);
        LocalDateTime in = LocalDateTime.of(2026, 6, 1, 8, 0);
        LocalDateTime currentRemind = LocalDateTime.of(2026, 6, 1, 9, 0);
        LocalDateTime expiredRemind = LocalDateTime.of(2026, 6, 1, 8, 30);
        parcel("R1", "13800000011", null, "01", 1, "0001", in, 6, currentRemind, in, true);
        parcel("R2", "13800000012", null, "01", 1, "0002", in, 6, currentRemind, in, true);
        db.update("INSERT INTO retention_sms(parcel_id,first_attempt_time,sent_time) VALUES ('R2',?,?)",
                currentRemind, currentRemind);
        parcel("O1", "13800000013", null, "01", 1, "0003", in, 1, expiredRemind, in, true);
        db.update("INSERT INTO retention_sms(parcel_id,first_attempt_time,sent_time) VALUES ('O1',?,?)",
                expiredRemind, expiredRemind);
        parcel("O2", "13800000014", null, "01", 1, "0004", in, 1, expiredRemind, in, true);
        db.update("UPDATE parcel SET is_occupying=false WHERE parcel_id='O2'");
        parcel("S1", "13800000015", null, "01", 1, "0005", in, 6, currentRemind, in, true);
        db.update("UPDATE parcel SET parcel_status=2,is_occupying=false WHERE parcel_id='S1'");
        db.update("INSERT INTO pickup_record(parcel_id,pickup_method,oper_id,register_time) VALUES ('S1',3,'OP01',?)",
                LocalDateTime.of(2026, 6, 1, 9, 30));
        parcel("S2", "13800000016", null, "01", 1, "0006", in, 6, currentRemind, in, true);
        db.update("UPDATE parcel SET parcel_status=2,is_occupying=false WHERE parcel_id='S2'");
        db.update("INSERT INTO pickup_record(parcel_id,pickup_method,oper_id,register_time) VALUES ('S2',3,'OP01',?)",
                LocalDateTime.of(2026, 5, 31, 15, 0));
        parcel("L1", "13800000017", null, "01", 1, "0007", in, 6, currentRemind, in, true);
        db.update("UPDATE parcel SET parcel_status=2,is_occupying=false WHERE parcel_id='L1'");
        db.update("INSERT INTO pickup_record(parcel_id,pickup_method,oper_id,register_time) VALUES ('L1',3,'OP01',?)",
                LocalDateTime.of(2026, 6, 1, 9, 45));
        db.update("""
                INSERT INTO exception_event(parcel_id,event_time,source,action,oper_id,exception_type,text,pending,handling)
                VALUES ('L1',?,'STAFF','CLOSE','OP01',3,'确认丢失','NONE','LOST')
                """, LocalDateTime.of(2026, 6, 1, 9, 50));
        parcel("X2", "13800000018", null, "02", 1, "0001", in, 6, currentRemind, in, true);
        advance(0);

        String base = "?shelfNo=01&inboundDate=2026-06-01";
        var retention1 = ledger(base + "&category=RETENTION&page=1&pageSize=1", staff, 200);
        assertThat(retention1.path("total").asInt()).isEqualTo(2);
        assertThat(retention1.path("items")).hasSize(1);
        assertThat(retention1.path("pendingCount").asInt()).isOne();
        assertThat(retention1.path("remindedCount").asInt()).isOne();
        assertThat(retention1.path("overdueOnShelf").asInt()).isOne();
        assertThat(retention1.path("overdueMoved").asInt()).isOne();
        assertThat(retention1.path("overdueUnshelved").asInt()).isZero();
        assertThat(retention1.path("todaySupplemented").asInt()).isOne();
        assertThat(retention1.path("page").asInt()).isOne();
        assertThat(retention1.path("pageSize").asInt()).isOne();
        var retention2 = ledger(base + "&category=RETENTION&page=2&pageSize=1", staff, 200);
        assertThat(retention2.path("items")).hasSize(1);
        assertThat(retention2.at("/items/0/parcelId").asText())
                .isNotEqualTo(retention1.at("/items/0/parcelId").asText());
        for (String field : new String[]{"total", "pendingCount", "remindedCount", "overdueOnShelf",
                "overdueMoved", "overdueUnshelved", "todaySupplemented"}) {
            assertThat(retention2.path(field).asInt()).as(field).isEqualTo(retention1.path(field).asInt());
        }
        var overdue1 = ledger(base + "&category=OVERDUE&page=1&pageSize=1", staff, 200);
        assertThat(overdue1.path("total").asInt()).isEqualTo(2);
        assertThat(overdue1.path("items")).hasSize(1);
        var overdue2 = ledger(base + "&category=OVERDUE&page=2&pageSize=1", staff, 200);
        assertThat(overdue2.path("items")).hasSize(1);
        for (String field : new String[]{"pendingCount", "remindedCount", "overdueOnShelf",
                "overdueMoved", "todaySupplemented"}) {
            assertThat(overdue1.path(field).asInt()).as(field).isEqualTo(retention1.path(field).asInt());
            assertThat(overdue2.path(field).asInt()).as(field).isEqualTo(retention1.path(field).asInt());
        }
        assertThat(ledger(base, staff, 200).path("total").asInt()).isEqualTo(4);

        var response = mvc.perform(get("/api/retention/parcels" + base + "&category=OVERDUE&exportCsv=true")
                .header("Authorization", "Bearer " + staff)).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).startsWith("text/csv");
        String csv = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\ufeff包裹编号,运单号,取件码,收件手机号尾号,当前位置,提醒时点,催领情况,截止时间");
        assertThat(csv).contains("O1", "O2", "WB-O1", "WB-O2", "01 号货架第 1 层", "超期区", "已发送", "未尝试")
                .doesNotContain("R1", "R2", "X2");

        String student = register("13800000019");
        var denied = request(get("/api/retention/parcels" + base + "&category=OVERDUE&exportCsv=true"),
                student, 403);
        assertThat(denied.path("code").asText()).isEqualTo("RETENTION_FORBIDDEN");
        assertThat(denied.path("message").asText()).isEqualTo("当前账户无权办理滞留或补登业务！");
    }

    @Test @DisplayName("TC-C01-06 人工催领超出时段")
    void outsideWindow() throws Exception {
        shelf("01", 1, 1);
        LocalDateTime in = LocalDateTime.of(2026, 5, 30, 10, 0);
        LocalDateTime boundary = LocalDateTime.of(2026, 6, 1, 10, 0);
        parcel("P15", "13800000015", null, "01", 1, "0015", in, 48, boundary, in, true);
        clearInvocations(sms);

        advance(-60);
        staff = submit("operator-sessions",
                Map.of("operId", "OP01", "credential", "staff-test", "workstationId", "W3"), null, 200)
                .get("accessToken").asText();
        scan();
        advance(-1);
        var early = reminder("P15", staff, 409);
        assertThat(early.path("code").asText()).isEqualTo("OUTSIDE_WINDOW");
        assertThat(early.path("message").asText()).isEqualTo("当前不在提醒时段内！");
        advance(1);
        var late = reminder("P15", staff, 409);
        assertThat(late.path("code").asText()).isEqualTo("OUTSIDE_WINDOW");
        assertThat(late.path("message").asText()).isEqualTo("当前不在提醒时段内！");
        assertThat(count("retention_sms")).isZero();

        advance(240);
        scan();
        verifyNoInteractions(sms);
        var overdue = ledger("?category=OVERDUE&shelfNo=01", staff, 200);
        assertThat(overdue.path("total").asInt()).isOne();
        assertThat(overdue.at("/items/0/parcelId").asText()).isEqualTo("P15");
        assertThat(ledger("?category=RETENTION&shelfNo=01", staff, 200).path("total").asInt()).isZero();
        assertThat(count("retention_sms")).isZero();
    }

    @Test @DisplayName("TC-C01-07 超期未上架与拒收件")
    void unshelvedAndRefused() throws Exception {
        shelf("01", 1, 1);
        LocalDateTime in = LocalDateTime.of(2026, 5, 29, 9, 0);
        LocalDateTime remind = LocalDateTime.of(2026, 5, 30, 9, 0);
        parcel("P16", "13800000016", null, "01", 1, "0016", in, 72, remind, null, false);
        parcel("P17", "13800000017", null, "01", 1, "0017", in, 72, remind, in, true);
        parcel("P18", "13800000018", null, "01", 1, "0018", in, 72, remind, in, true);
        db.update("UPDATE parcel SET is_occupying=false WHERE parcel_id='P18'");
        db.update("INSERT INTO refusal_request(parcel_id,requested_time,request_source) VALUES ('P17',?,0)",
                LocalDateTime.of(2026, 5, 31, 10, 0));
        clearInvocations(sms);
        advance(0);

        var overdue = ledger("?category=OVERDUE&shelfNo=01", staff, 200);
        assertThat(overdue.path("total").asInt()).isEqualTo(2);
        assertThat(overdue.path("overdueUnshelved").asInt()).isOne();
        assertThat(overdue.path("overdueMoved").asInt()).isOne();
        assertThat(overdue.path("overdueOnShelf").asInt()).isZero();
        var byId = new java.util.HashMap<String, JsonNode>();
        for (JsonNode row : overdue.path("items")) byId.put(row.path("parcelId").asText(), row);
        assertThat(byId).containsOnlyKeys("P16", "P18");
        assertThat(byId.get("P16").path("location").asText()).isEqualTo("待上架");
        assertThat(byId.get("P16").path("occupied").asBoolean()).isFalse();
        assertThat(byId.get("P18").path("location").asText()).isEqualTo("超期区");
        assertThat(byId.get("P18").path("occupied").asBoolean()).isFalse();

        var all = ledger("?category=ALL_IN_STOCK&shelfNo=01", staff, 200);
        assertThat(all.path("total").asInt()).isEqualTo(3);
        var allById = new java.util.HashMap<String, JsonNode>();
        for (JsonNode row : all.path("items")) allById.put(row.path("parcelId").asText(), row);
        assertThat(allById).containsOnlyKeys("P16", "P17", "P18");
        assertThat(allById.get("P17").path("location").asText()).isEqualTo("01 号货架第 1 层");
        assertThat(allById.get("P17").path("occupied").asBoolean()).isTrue();

        var notReady = move("P16", true, staff, 404);
        assertThat(notReady.path("code").asText()).isEqualTo("PARCEL_NOT_READY");
        assertThat(notReady.path("message").asText()).isEqualTo("请核对包裹编号和在库状态！");
        var blocked = move("P17", true, staff, 409);
        assertThat(blocked.path("code").asText()).isEqualTo("RETENTION_BLOCKED");
        assertThat(blocked.path("message").asText()).isEqualTo("请先核查拒收申请或调查记录！");
        assertThat(stock("01", 1)).isOne();
        assertThat(occupying("P17")).isTrue();

        scan();
        verifyNoInteractions(sms);
        assertThat(count("retention_sms")).isZero();
    }

    // ---- TC-C02 ----

    @Test @DisplayName("TC-C02-01 手动确认停用与仍在架核查")
    void studentDeniedAndOnShelf() throws Exception {
        String student = register("13800000001");
        String u1 = db.queryForObject("SELECT user_id FROM user_account WHERE mobile='13800000001'", String.class);
        shelf("01", 2, 2);
        LocalDateTime in = LocalDateTime.of(2026, 6, 1, 9, 0);
        LocalDateTime remind = LocalDateTime.of(2026, 6, 2, 9, 0);
        LocalDateTime shelved = LocalDateTime.of(2026, 6, 1, 9, 30);
        parcel("P9", "13800000001", u1, "01", 2, "0009", in, 72, remind, shelved, true);
        parcel("P10", "13800000010", null, "01", 2, "0010", in, 72, remind, shelved, true);
        advance(0);

        var denied = review("P9", Map.of("result", "TAKEN"), student, 403);
        assertThat(denied.path("code").asText()).isEqualTo("RETENTION_FORBIDDEN");
        assertThat(denied.path("message").asText()).isEqualTo("当前账户无权办理滞留或补登业务！");
        var feedback = submit("parcels/P9/exceptions",
                Map.of("exceptionType", 0, "description", "已取走仍显示待取"), student, 201);
        assertThat(feedback.path("result").asText()).isEqualTo("ACCEPTED");
        assertThat(count("exception_event WHERE parcel_id='P9' AND source='USER'")).isOne();
        assertThat(count("pickup_record")).isZero();
        assertThat(status("P9")).isZero();
        assertThat(occupying("P9")).isTrue();
        assertThat(stock("01", 2)).isEqualTo(2);

        var onShelf = review("P10", Map.of("result", "ON_SHELF"), staff, 200);
        assertThat(onShelf.path("result").asText()).isEqualTo("ON_SHELF");
        assertThat(onShelf.path("parcelId").asText()).isEqualTo("P10");
        assertThat(onShelf.path("location").asText()).isEqualTo("01 号货架第 2 层");
        assertThat(count("pickup_record")).isZero();
        assertThat(status("P10")).isZero();
        assertThat(occupying("P10")).isTrue();
        assertThat(occupying("P9")).isTrue();
        assertThat(stock("01", 2)).isEqualTo(2);
    }

    String operator2() throws Exception {
        db.update("INSERT INTO operator(oper_id,oper_name) VALUES ('OP02','值班员二') ON CONFLICT (oper_id) DO NOTHING");
        db.update("""
                INSERT INTO operator_credential(oper_id,password_hash)
                SELECT 'OP02',password_hash FROM operator_credential WHERE oper_id='OP01'
                ON CONFLICT (oper_id) DO NOTHING
                """);
        return submit("operator-sessions",
                Map.of("operId", "OP02", "credential", "staff-test", "workstationId", "W2"), null, 200)
                .get("accessToken").asText();
    }

    @Test @DisplayName("TC-C02-02 取件人未知的补登")
    void unknownPickerSupplement() throws Exception {
        String op2 = operator2();
        shelf("01", 1, 1);
        LocalDateTime in = LocalDateTime.of(2026, 5, 31, 10, 0);
        parcel("P11", "13800000011", null, "01", 1, "0011", in, 48, LocalDateTime.of(2026, 6, 1, 10, 0), in, true);
        clearInvocations(sms);
        advance(0);

        var invalid = review("P11", Map.of("result", "TAKEN", "pickerMobile", "", "relation", 1), op2, 400);
        assertThat(invalid.path("code").asText()).isEqualTo("INVALID_RELATION");
        assertThat(invalid.path("message").asText()).isEqualTo("请核对取件人和取件关系！");
        assertThat(count("pickup_record")).isZero();
        assertThat(occupying("P11")).isTrue();
        assertThat(stock("01", 1)).isOne();

        db.update("UPDATE shelf_location SET stored_count=2 WHERE shelf_no='01' AND layer_no=1");
        var mismatch = review("P11", Map.of("result", "TAKEN"), op2, 409);
        assertThat(mismatch.path("code").asText()).isEqualTo("COUNT_MISMATCH");
        assertThat(stock("01", 1)).isEqualTo(2);
        assertThat(occupying("P11")).isTrue();
        assertThat(status("P11")).isZero();
        assertThat(count("pickup_record")).isZero();
        assertThat(count("notice_message")).isZero();
        verifyNoInteractions(sms);
        submit("shelf-locations/recount", Map.of("shelfNo", "01", "layerNo", 1), op2, 200);

        var first = review("P11", Map.of("result", "TAKEN"), op2, 201);
        assertThat(first.path("result").asText()).isEqualTo("SUPPLEMENTED");
        assertThat(first.path("parcelId").asText()).isEqualTo("P11");
        var pickup = first.path("pickup");
        assertThat(pickup.path("pickupId").asLong()).isPositive();
        assertThat(pickup.path("method").asInt()).isEqualTo(3);
        assertThat(pickup.path("registerTime").asText()).isEqualTo("2026-06-01T10:00:00+08:00");
        assertThat(pickup.path("smsResult").asText()).isEqualTo("SENT");
        assertThat(pickup.path("appResult").asText()).isEqualTo("SKIPPED");
        assertThat(pickup.path("confirmedLost").asBoolean()).isFalse();
        assertThat(pickup.path("relation").isMissingNode() || pickup.path("relation").isNull()).isTrue();
        var row = db.queryForMap("""
                SELECT pickup_method,oper_id,picker_id,picker_relation,photo_ref,register_time
                FROM pickup_record WHERE parcel_id='P11'
                """);
        assertThat(((Number) row.get("pickup_method")).intValue()).isEqualTo(3);
        assertThat(row.get("oper_id")).isEqualTo("OP02");
        assertThat(row.get("picker_id")).isNull();
        assertThat(row.get("picker_relation")).isNull();
        assertThat(row.get("photo_ref")).isNull();
        assertThat(row.get("register_time").toString()).startsWith("2026-06-01 10:00:00");
        assertThat(stock("01", 1)).isZero();
        assertThat(status("P11")).isEqualTo(2);
        assertThat(occupying("P11")).isFalse();

        var again = review("P11", Map.of("result", "TAKEN"), op2, 200);
        assertThat(again.path("result").asText()).isEqualTo("EXISTING");
        assertThat(again.path("pickup").path("pickupId").asLong()).isEqualTo(pickup.path("pickupId").asLong());
        assertThat(again.path("pickup").path("method").asInt()).isEqualTo(3);
        assertThat(again.path("pickup").path("registerTime").asText()).isEqualTo(pickup.path("registerTime").asText());
        assertThat(again.path("pickup").path("smsResult").asText()).isEqualTo("SKIPPED");
        assertThat(again.path("pickup").path("appResult").asText()).isEqualTo("SKIPPED");
        assertThat(again.path("pickup").path("confirmedLost").asBoolean()).isFalse();
        assertThat(count("pickup_record")).isOne();
        assertThat(stock("01", 1)).isZero();
        verify(sms).send(eq("13800000011"), contains("工作人员补登"));
    }

    @Test @DisplayName("TC-C02-02 补登提交后短信失败仍保留回执，重试不重发")
    void supplementSmsFailure() throws Exception {
        shelf("01", 1, 1);
        LocalDateTime in = LocalDateTime.of(2026, 5, 31, 10, 0);
        parcel("P11", "13800000011", null, "01", 1, "0011", in, 48, in.plusHours(24), in, true);
        doReturn(false).when(sms).send(anyString(), anyString());
        var saved = review("P11", Map.of("result", "TAKEN"), staff, 201);
        assertThat(saved.at("/pickup/smsResult").asText()).isEqualTo("FAILED");
        var retry = review("P11", Map.of("result", "TAKEN"), staff, 200);
        assertThat(retry.at("/pickup/pickupId")).isEqualTo(saved.at("/pickup/pickupId"));
        assertThat(retry.at("/pickup/smsResult").asText()).isEqualTo("SKIPPED");
        verify(sms).send(anyString(), anyString());
        assertThat(stock("01", 1)).isZero();
    }

    @Test @DisplayName("TC-C02-03 超期区漏扫核实")
    void movedParcelSupplement() throws Exception {
        String student = register("13800000001");
        String u1 = db.queryForObject("SELECT user_id FROM user_account WHERE mobile='13800000001'", String.class);
        db.update("INSERT INTO user_account(user_id,mobile) VALUES ('U2','13800000002')");
        shelf("01", 1, 2);
        LocalDateTime in = LocalDateTime.of(2026, 5, 30, 9, 0);
        LocalDateTime remind = LocalDateTime.of(2026, 5, 31, 9, 0);
        parcel("P12", "13800000001", u1, "01", 1, "0012", in, 48, remind, in, true);
        LocalDateTime otherIn = LocalDateTime.of(2026, 5, 31, 10, 0);
        parcel("P13", "13800000013", null, "01", 1, "0013", otherIn, 72, LocalDateTime.of(2026, 6, 2, 10, 0), otherIn, true);
        move("P12", true, staff, 200);
        clearInvocations(sms);
        advance(0);
        assertThat(ledger("?category=OVERDUE&shelfNo=01", staff, 200).path("total").asInt()).isOne();

        var unknownMobile = review("P12", Map.of("result", "TAKEN", "pickerMobile", "13800000003"), staff, 400);
        assertThat(unknownMobile.path("code").asText()).isEqualTo("INVALID_PICKER_MOBILE");
        assertThat(unknownMobile.path("message").asText()).isEqualTo("请核对取件手机号，未知时留空！");
        var conflict = review("P12",
                Map.of("result", "TAKEN", "pickerMobile", "13800000002", "relation", 0), staff, 400);
        assertThat(conflict.path("code").asText()).isEqualTo("INVALID_RELATION");
        assertThat(conflict.path("message").asText()).isEqualTo("请核对取件人和取件关系！");
        assertThat(count("pickup_record")).isZero();
        assertThat(status("P12")).isZero();
        assertThat(occupying("P12")).isFalse();
        assertThat(stock("01", 1)).isOne();

        var done = review("P12",
                Map.of("result", "TAKEN", "pickerMobile", "+86 13800000002", "relation", 1), staff, 201);
        assertThat(done.path("result").asText()).isEqualTo("SUPPLEMENTED");
        assertThat(done.path("pickup").path("method").asInt()).isEqualTo(3);
        assertThat(done.path("pickup").path("relation").asInt()).isEqualTo(1);
        assertThat(done.path("pickup").path("smsResult").asText()).isEqualTo("SENT");
        assertThat(done.path("pickup").path("appResult").asText()).isEqualTo("RECORDED");
        var row = db.queryForMap("""
                SELECT pickup_method,oper_id,picker_id,picker_relation FROM pickup_record WHERE parcel_id='P12'
                """);
        assertThat(((Number) row.get("pickup_method")).intValue()).isEqualTo(3);
        assertThat(row.get("oper_id")).isEqualTo("OP01");
        assertThat(row.get("picker_id")).isEqualTo("U2");
        assertThat(((Number) row.get("picker_relation")).intValue()).isOne();
        assertThat(stock("01", 1)).isOne();
        assertThat(status("P12")).isEqualTo(2);
        assertThat(occupying("P12")).isFalse();
        assertThat(ledger("?category=OVERDUE&shelfNo=01", staff, 200).path("total").asInt()).isZero();
        assertThat(count("notice_message WHERE recipient_id='" + u1 + "' AND parcel_id='P12'")).isOne();
        assertThat(db.queryForObject("SELECT content FROM notice_message WHERE parcel_id='P12'", String.class))
                .contains("工作人员补登", "非本人代取");
        verify(sms, times(1)).send(eq("13800000001"), contains("工作人员补登"));
        assertThat(student).isNotBlank();
    }

    @Test @DisplayName("TC-C02-04 找不到实物且无取走证据")
    void unlocatedReferral() throws Exception {
        shelf("01", 1, 1);
        LocalDateTime in = LocalDateTime.of(2026, 5, 30, 10, 0);
        parcel("P13", "13800000013", null, "01", 1, "0013", in, 48,
                LocalDateTime.of(2026, 5, 31, 10, 0), in, true);
        advance(0);

        var blank = review("P13", Map.of("result", "UNLOCATED", "description", "   "), staff, 400);
        assertThat(blank.path("code").asText()).isEqualTo("DESCRIPTION_REQUIRED");
        assertThat(blank.path("message").asText()).isEqualTo("请填写现场核查经过！");
        assertThat(count("pickup_record")).isZero();
        assertThat(count("exception_event")).isZero();
        assertThat(db.queryForObject("SELECT exception_status FROM parcel WHERE parcel_id='P13'", Integer.class)).isNull();
        assertThat(occupying("P13")).isTrue();
        assertThat(stock("01", 1)).isOne();

        String description = " 原层和超期区均无实物，未查到交付记录 ";
        var referred = review("P13", Map.of("result", "UNLOCATED", "description", description), staff, 200);
        assertThat(referred.path("result").asText()).isEqualTo("REFERRED");
        assertThat(referred.path("parcelId").asText()).isEqualTo("P13");
        assertThat(referred.path("exceptionStatus").asInt()).isZero();
        var parcel = db.queryForMap("""
                SELECT parcel_status,is_occupying,pickup_code,exception_type,exception_status,exception_record
                FROM parcel WHERE parcel_id='P13'
                """);
        assertThat(((Number) parcel.get("parcel_status")).intValue()).isZero();
        assertThat(parcel.get("is_occupying")).isEqualTo(true);
        assertThat(parcel.get("pickup_code")).isEqualTo("01-1-0013");
        assertThat(((Number) parcel.get("exception_type")).intValue()).isEqualTo(3);
        assertThat(((Number) parcel.get("exception_status")).intValue()).isZero();
        assertThat((String) parcel.get("exception_record")).contains("补登转入", "原层和超期区均无实物");
        assertThat(count("exception_event WHERE parcel_id='P13' AND source='CHECK' AND exception_type=3 AND pending='NONE'"))
                .isOne();
        assertThat(db.queryForObject("SELECT text FROM exception_event WHERE parcel_id='P13'", String.class))
                .isEqualTo("原层和超期区均无实物，未查到交付记录");
        assertThat(count("pickup_record")).isZero();
        assertThat(stock("01", 1)).isOne();
        assertThat(occupying("P13")).isTrue();
    }

    @Test @DisplayName("TC-C02-05 扫码与漏扫补登并发")
    void concurrentSelfService() throws Exception {
        String student = register("13800000001");
        String u1 = db.queryForObject("SELECT user_id FROM user_account WHERE mobile='13800000001'", String.class);
        shelf("01", 1, 1);
        LocalDateTime in = LocalDateTime.of(2026, 5, 30, 10, 0);
        parcel("P14", "13800000001", u1, "01", 1, "0014", in, 48,
                LocalDateTime.of(2026, 5, 31, 10, 0), in, true);
        clearInvocations(sms);
        advance(0);

        String kiosk = submit("device-sessions", Map.of("deviceId", "KIOSK-01", "credential", "device-test"),
                null, 200).path("accessToken").asText();
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", bytes);
        var file = new MockMultipartFile("photo", "现场.png", "image/png", bytes.toByteArray());
        String photo = request(multipart("/api/parcels/P14/pickup-photo").file(file), kiosk, 200).asText();
        String identity = request(post("/api/me/identity-code"), student, 200).path("identityCode").asText();
        var scan = Map.of("parcelId", "P14", "pickupCode", "01-1-0014", "matched", true,
                "identityCode", identity, "photoRef", photo);

        record Calls(Future<JsonNode> kiosk, Future<JsonNode> staff) {}
        try (var pool = Executors.newFixedThreadPool(2)) {
            Calls calls = tx.execute(status -> {
                // 暂锁货架层，让扫码先取得包裹锁，再让补登等待扫码提交。
                db.queryForObject("SELECT stored_count FROM shelf_location WHERE shelf_no='01' AND layer_no=1 FOR UPDATE",
                        Integer.class);
                var self = pool.submit(() -> submit("pickups", scan, kiosk, 201));
                await().atMost(5, TimeUnit.SECONDS).until(() -> count("pg_locks WHERE NOT granted") == 1);
                var staffCall = pool.submit(() -> review("P14", Map.of("result", "TAKEN"), staff, 200));
                await().atMost(5, TimeUnit.SECONDS).until(() -> count("pg_locks WHERE NOT granted") == 2);
                return new Calls(self, staffCall);
            });
            JsonNode saved = calls.kiosk().get(5, TimeUnit.SECONDS);
            assertThat(saved.path("smsResult").asText()).isEqualTo("SENT");
            assertThat(saved.path("appResult").asText()).isEqualTo("RECORDED");
            JsonNode result = calls.staff().get(5, TimeUnit.SECONDS);
            assertThat(result.path("result").asText()).isEqualTo("EXISTING");
            var pickup = result.path("pickup");
            assertThat(pickup.path("pickupId").asLong()).isPositive().isEqualTo(saved.path("pickupId").asLong());
            assertThat(pickup.path("method").asInt()).isZero();
            assertThat(pickup.path("registerTime").asText()).isEqualTo("2026-06-01T10:00:00+08:00");
            assertThat(pickup.path("relation").asInt()).isZero();
            assertThat(pickup.path("smsResult").asText()).isEqualTo("SKIPPED");
            assertThat(pickup.path("appResult").asText()).isEqualTo("SKIPPED");
            assertThat(pickup.path("confirmedLost").asBoolean()).isFalse();
        }

        assertThat(count("pickup_record WHERE parcel_id='P14'")).isOne();
        assertThat(count("pickup_record WHERE parcel_id='P14' AND pickup_method=0")).isOne();
        assertThat(count("notice_message WHERE parcel_id='P14' AND recipient_id='" + u1 + "'")).isOne();
        verify(sms, times(1)).send(eq("13800000001"), contains("自助扫码"));
        assertThat(stock("01", 1)).isZero();
        assertThat(status("P14")).isEqualTo(2);
        assertThat(occupying("P14")).isFalse();

        var today = ledger("?category=ALL_IN_STOCK&shelfNo=01&inboundDate=2026-05-30", staff, 200);
        assertThat(today.path("todaySupplemented").asInt()).isZero();
        assertThat(count("pickup_record WHERE parcel_id='P14' AND pickup_method=0")).isOne();
        assertThat(student).isNotBlank();
    }
}
