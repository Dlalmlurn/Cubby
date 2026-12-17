package cn.cubby.inbound;

import cn.cubby.AcceptanceTest;
import com.fasterxml.jackson.databind.JsonNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

// 扫码枪读码、相机现场拍摄、纸质标签和打印机由系统测试手工执行。Web 交互另见 Playwright。
class InboundTest extends AcceptanceTest {
    static final String MOBILE = "13800000000";
    static final String OTHER = "13800000002";
    @org.junit.jupiter.api.io.TempDir static java.nio.file.Path directory;
    String staff;

    @DynamicPropertySource
    static void directory(DynamicPropertyRegistry registry) {
        registry.add("cubby.inbound.photo-directory", () -> directory.toString());
    }

    @BeforeEach
    void setup() throws Exception {
        db.update("INSERT INTO shelf_location(shelf_no,layer_no) VALUES ('01',1),('01',2)");
        staff = operator();
    }

    Map<String,Object> data(String bill) {
        return new HashMap<>(Map.of("waybillNo",bill,"carrierName","EMS","recipientMobile",MOBILE,
                "shelfNo","01","layerNo",2,"packagingStatus",0));
    }

    JsonNode create(Map<String,Object> input) throws Exception {
        return submit("parcels",input,staff,201).get("parcel");
    }

    String add(String bill) throws Exception {
        return create(data(bill)).get("parcelId").asText();
    }

    JsonNode shelve(String id, int layer, int status) throws Exception {
        return submit("parcels/"+id+"/shelving", Map.of("actualShelfNo","01","actualLayerNo",layer),staff,status);
    }

    JsonNode ledger(String query) throws Exception {
        return request(get("/api/parcels" + query),staff,200);
    }

    int stored() {
        return db.queryForObject("SELECT stored_count FROM shelf_location WHERE shelf_no='01' AND layer_no=2",Integer.class);
    }

    int count(String sql) { return db.queryForObject("SELECT count(*) FROM " + sql,Integer.class); }

    void returned(String id) {
        db.update("UPDATE parcel SET parcel_status=3,return_time=inbound_time,return_reason=1 WHERE parcel_id=?",id);
    }

    byte[] jpeg() throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(8,8,BufferedImage.TYPE_INT_RGB),"jpeg",out);
        return out.toByteArray();
    }

    String photo() throws Exception {
        var file = new MockMultipartFile("photo","现场.jpg","image/jpeg",jpeg());
        return request(multipart("/api/inbound-photos").file(file),staff,201).get("photoRef").asText();
    }

    @Test @DisplayName("TC-A01-01 在库、出库、退回分流和跨公司同号")
    void duplicates() throws Exception {
        var input = data("TEST-A01");
        input.put("carrierName","顺丰速运");
        input.put("packagingStatus",1);
        input.put("photoRefs",List.of(photo()));
        var original = create(input);
        input.remove("photoRefs");
        input.put("waybillNo","  TEST-A01 ");
        var duplicate = submit("parcels",input,staff,409);
        assertThat(duplicate.get("code").asText()).isEqualTo("DUPLICATE_WAYBILL");
        assertThat(duplicate.get("parcel")).isEqualTo(original);
        var out = data("TEST-A01B");
        out.put("carrierName","中通快递");
        String old = create(out).get("parcelId").asText();
        db.update("UPDATE parcel SET parcel_status=2 WHERE parcel_id=?",old);
        db.update("INSERT INTO pickup_record(parcel_id,pickup_method,oper_id,register_time) VALUES (?,3,'OP01','2026-06-01 11:00')",old);
        assertThat(submit("parcels",out,staff,409).get("message").asText()).contains("2026-06-01 11:00:00","交还快递员");
        var redelivery = data("TEST-A01C");
        redelivery.put("carrierName","圆通速递");
        String first = create(redelivery).get("parcelId").asText();
        returned(first);
        assertThat(submit("parcels",redelivery,staff,409).get("code").asText()).isEqualTo("RETURNED_BEFORE");
        assertThat(count("parcel")).isEqualTo(3);
        redelivery.put("redeliveryConfirmed",true);
        var second = create(redelivery);
        assertThat(second.get("parcelId").asText()).isNotEqualTo(first);
        assertThat(submit("parcels",redelivery,staff,409).get("parcel")).isEqualTo(second);
        assertThat(count("parcel WHERE parcel_status=3")).isOne();
        assertThat(add("TEST-A01")).isNotEqualTo(original.get("parcelId").asText());
        assertThat(count("parcel")).isEqualTo(5);
    }

    @Test @DisplayName("TC-A01-02 错投由浏览器拦截，接口拒绝匿名和学生")
    void roles() throws Exception {
        var input = data("TEST-A02");
        submit("parcels",input,null,401);
        assertThat(submit("parcels",input,register(MOBILE),403).path("code").asText()).isEqualTo("STAFF_ONLY");
        assertThat(count("parcel")).isZero();
    }

    @Test @DisplayName("TC-A01-03 上海跨日时限、首号、经办人和账户")
    void registration() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-12-17T15:30:00Z"));
        staff = operator();
        register(MOBILE);
        var input = data(" TEST-A03 ");
        input.put("recipientMobile"," +8613800000000 ");
        input.put("carrierName","顺丰速运");
        var p = create(input);
        assertThat(p.get("waybillNo").asText()).isEqualTo("TEST-A03");
        assertThat(p.get("recipientMobile").asText()).isEqualTo(MOBILE);
        assertThat(p.get("inboundOperId").asText()).isEqualTo("OP01");
        assertThat(p.get("recipientId").asText()).isEqualTo(db.queryForObject("SELECT user_id FROM user_account",String.class));
        assertThat(p.get("pickupCode").asText()).isEqualTo("01-2-0000");
        assertThat(p.get("parcelStatus").asInt()).isZero();
        assertThat(p.get("inboundTime").asText()).isEqualTo("2026-12-17T23:30:00+08:00");
        assertThat(p.get("remindTime").asText()).isEqualTo("2026-12-18T23:30:00+08:00");
        assertThat(p.get("expireTime").asText()).isEqualTo("2026-12-20T23:30:00+08:00");
        assertThat(stored()).isZero();
    }

    @Test @DisplayName("TC-A01-04 号码、破损照片、读取权限")
    void photos() throws Exception {
        var input = data("TEST-A04");
        input.put("packagingStatus",1);
        for (var entry : Map.of("13800","INVALID_MOBILE","12800000000","INVALID_PREFIX",MOBILE,"PHOTO_REQUIRED").entrySet()) {
            input.put("recipientMobile",entry.getKey());
            assertThat(submit("parcels",input,staff,400).path("code").asText()).isEqualTo(entry.getValue());
        }
        var fake = new MockMultipartFile("photo","bad.jpg","image/jpeg",new byte[]{1});
        request(multipart("/api/inbound-photos").file(fake),staff,400);
        assertThat(count("parcel")).isZero();
        input.put("recipientMobile",MOBILE);
        input.put("photoRefs",List.of("../fake.jpg"));
        submit("parcels",input,staff,400);
        var refs = List.of(photo(),photo());
        input.put("photoRefs",refs);
        var p = create(input);
        assertThat(p.get("photoRefs")).isEqualTo(json.valueToTree(refs));
        for (var ref : refs) {
            String path = "/api/parcels/"+p.get("parcelId").asText()+"/inbound-photos/"+ref;
            var result = mvc.perform(get(path).header("Authorization","Bearer "+staff)).andReturn().getResponse();
            assertThat(result.getContentAsByteArray()).isEqualTo(jpeg());
            request(get("/api/parcels/other/inbound-photos/"+ref),staff,404);
        }
    }

    @Test @DisplayName("TC-A01-05 台账分页筛选和全站统计")
    void statistics() throws Exception {
        var user = register(MOBILE);
        var damaged = data("AX00");
        damaged.put("packagingStatus",1);
        damaged.put("photoRefs",List.of(photo(),photo()));
        String old = create(damaged).get("parcelId").asText();
        db.update("UPDATE parcel SET inbound_time=inbound_time-interval '1 day',expire_time=expire_time-interval '1 day',remind_time=remind_time-interval '1 day'");
        shelve(old,2,200);
        damaged.put("waybillNo","AX01");
        create(damaged);
        advance(1);
        shelve(add("AX02"),2,200);
        damaged.put("waybillNo","AX03");
        damaged.put("carrierName","中通快递");
        returned(create(damaged).get("parcelId").asText());
        request(get("/api/parcels"),user,403);
        String q = "?waybillKeyword=X0&inboundDate=2026-06-01&carrierName=EMS&pageSize=1&page=";
        var first = ledger(q+"1");
        var second = ledger(q+"2");
        assertThat(first.path("total").asInt()).isEqualTo(2);
        assertThat(first.at("/items/0/waybillNo").asText()).isEqualTo("AX02");
        assertThat(second.at("/items/0/waybillNo").asText()).isEqualTo("AX01");
        assertThat(second.at("/items/0/photoRefs").size()).isEqualTo(2);
        var stats = first.get("statistics");
        assertThat(stats).isEqualTo(second.get("statistics")).isEqualTo(ledger("").get("statistics"));
        assertThat(stats.get("inboundToday").asInt()).isEqualTo(3);
        assertThat(stats.get("inStock").asInt()).isEqualTo(3);
        assertThat(stats.get("damagedToday").asInt()).isEqualTo(2);
        assertThat(stats.at("/byLayer/0/storedCount").asInt()).isEqualTo(2);
        assertThat(ledger("?carrierName=中通快递").get("total").asInt()).isOne();
        assertThat(ledger("?pendingShelving=true&pickupCode=01-2-0001").get("total").asInt()).isOne();
        request(get("/api/parcels?page=0"),staff,400);
        // TC-A01-05，评审 #11：未上架和已退回均不进待取列表，在架件显示货架层。
        var ready = request(get("/api/me/parcels?status=READY"),user,200);
        assertThat(ready.get("total").asInt()).isEqualTo(2);
        for (var item : ready.get("items")) {
            assertThat(item.path("currentLocation").asText()).isEqualTo("01 号货架第 2 层");
            assertThat(item.path("pickupCode").asText()).startsWith("01-2-");
        }
        assertThat(request(get("/api/me/parcels?status=READY"),register(OTHER),200).get("total").asInt()).isZero();
    }

    @Test @DisplayName("TC-A01-06 连续登记 60 件及当日查询耗时")
    void performance() throws Exception {
        long startTime = System.nanoTime();
        for (int i=1;i<=60;i++) {
            long before = System.nanoTime();
            add("TEST-P%02d".formatted(i));
            assertThat(System.nanoTime()-before).isLessThanOrEqualTo(2_000_000_000L);
        }
        assertThat(System.nanoTime()-startTime).isLessThanOrEqualTo(60_000_000_000L);
        long before = System.nanoTime();
        assertThat(ledger("?waybillKeyword=TEST-P&carrierName=EMS&inboundDate=2026-06-01").get("total").asInt()).isEqualTo(60);
        assertThat(System.nanoTime()-before).isLessThanOrEqualTo(2_000_000_000L);
    }

    void fill(int n) {
        db.update("""
                INSERT INTO parcel(carrier_name,waybill_no,recipient_mobile,shelf_no,layer_no,packaging_status,
                    pickup_suffix,inbound_time,keep_hours,expire_time,remind_time,inbound_oper_id)
                SELECT 'EMS','seed-'||i,?,'01',2,0,lpad(i::text,4,'0'),'2026-05-31',72,'2026-06-03','2026-06-01','OP01'
                FROM generate_series(0,?-1) i
                """,MOBILE,n);
    }

    @Test @DisplayName("TC-A02-01 调查和未上架均占号，预览不占号")
    void suffix() throws Exception {
        fill(42);
        db.update("UPDATE parcel SET exception_type=1,exception_status=1,exception_record='调查' WHERE pickup_suffix='0041'");
        for (int i=0;i<2;i++) {
            var preview = request(get("/api/parcels/pickup-suffix?shelfNo=01&layerNo=2"),staff,200);
            assertThat(preview.get("pickupSuffix").asText()).isEqualTo("0042");
        }
        assertThat(create(data("TEST-A02-1")).path("pickupCode").asText()).isEqualTo("01-2-0042");
        assertThat(create(data("TEST-A02-2")).path("pickupCode").asText()).isEqualTo("01-2-0043");
    }

    @Test @DisplayName("TC-A02-02 库位不存在、满层、释放复用及消息归属")
    void exhausted() throws Exception {
        fill(10000);
        var input = data("TEST-FULL");
        input.remove("layerNo");
        assertThat(submit("parcels",input,staff,400).path("code").asText()).isEqualTo("LOCATION_REQUIRED");
        input.put("layerNo",3);
        assertThat(submit("parcels",input,staff,404).path("code").asText()).isEqualTo("SHELF_NOT_FOUND");
        input.put("layerNo",2);
        assertThat(submit("parcels",input,staff,409).path("code").asText()).isEqualTo("SUFFIX_EXHAUSTED");
        assertThat(count("parcel")).isEqualTo(10000);
        var id = db.queryForObject("SELECT parcel_id FROM parcel WHERE pickup_suffix='0007'",String.class);
        db.update("INSERT INTO user_account(user_id,mobile) VALUES ('prior',?)",MOBILE);
        db.update("INSERT INTO notice_message(event_key,recipient_id,parcel_id,title,content) VALUES ('old','prior',?,'旧','原件')",id);
        returned(id);
        var result = create(input);
        assertThat(result.get("pickupCode").asText()).isEqualTo("01-2-0007");
        assertThat(result.get("parcelId").asText()).isNotEqualTo(id);
        assertThat(db.queryForObject("SELECT parcel_id FROM notice_message",String.class)).isEqualTo(id);
    }

    @Test @DisplayName("TC-A02-03 取号后首笔写入暂停并回滚，第二笔等锁")
    void concurrent() throws Exception {
        var other = submit("operator-sessions", Map.of("operId","OP01","credential","staff-test","workstationId","W2"),
                null,200).get("accessToken").asText();
        db.execute("""
                CREATE OR REPLACE FUNCTION pause_inbound() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.waybill_no='TEST-LOCK1' THEN
                        PERFORM pg_advisory_xact_lock(6020301);
                        RAISE EXCEPTION '模拟写入失败';
                    END IF;
                    RETURN NEW;
                END $$;
                CREATE TRIGGER pause_before_insert BEFORE INSERT ON parcel FOR EACH ROW EXECUTE FUNCTION pause_inbound();
                """);
        try (var pool = Executors.newFixedThreadPool(2); var gate = db.getDataSource().getConnection()) {
            gate.setAutoCommit(false);
            Future<JsonNode> first;
            Future<JsonNode> second;
            try (var stmt = gate.createStatement()) {
                stmt.execute("SELECT pg_advisory_xact_lock(6020301)");
                first = pool.submit(() -> submit("parcels",data("TEST-LOCK1"),staff,500));
                await().atMost(Duration.ofSeconds(8)).until(() -> count("pg_locks WHERE locktype='advisory' AND objid=6020301 AND NOT granted") == 1);
                second = pool.submit(() -> submit("parcels",data("TEST-LOCK2"),other,201));
                await().atMost(Duration.ofSeconds(8)).until(() -> count("pg_stat_activity WHERE wait_event_type='Lock' AND query LIKE 'SELECT stored_count%FOR UPDATE%'") > 0);
                assertThat(second.isDone()).isFalse();
            } finally {
                gate.rollback();
            }
            assertThat(first.get().path("code").asText()).isEqualTo("COMMIT_FAILED");
            assertThat(second.get().at("/parcel/pickupCode").asText()).isEqualTo("01-2-0000");
            assertThat(count("parcel")).isOne();
        } finally {
            db.execute("DROP TRIGGER pause_before_insert ON parcel; DROP FUNCTION pause_inbound()");
        }
    }

    @Test @DisplayName("TC-A03-01 原码补打、位置复核、首次上架与提交后短信")
    void shelving() throws Exception {
        fill(42);
        db.update("INSERT INTO user_account(mobile) VALUES (?)",MOBILE);
        db.update("UPDATE shelf_location SET stored_count=5 WHERE layer_no=2");
        String id = add("P1");
        String label = "/api/parcels/"+id+"/label";
        assertThat(request(get(label),staff,200).get("pickupCode").asText()).isEqualTo("01-2-0042");
        assertThat(shelve(id,1,409).get("code").asText()).isEqualTo("LOCATION_MISMATCH");
        assertThat(stored()).isEqualTo(5);
        assertThat(count("parcel WHERE shelved_time IS NOT NULL")).isZero();
        verifyNoInteractions(sms);
        when(sms.send(eq(MOBILE),anyString())).thenAnswer(inv -> stored()==6 && count("notice_message")==1);
        var result = shelve(id,2,200);
        assertThat(result.path("smsResult").asText()).isEqualTo("SENT");
        assertThat(result.path("appResult").asText()).isEqualTo("RECORDED");
        assertThat(result.path("isOccupying").asBoolean()).isTrue();
        var again = shelve(id,2,200);
        assertThat(again.path("result").asText()).isEqualTo("ALREADY_SHELVED");
        assertThat(again.get("shelvedTime")).isEqualTo(result.get("shelvedTime"));
        request(get(label),staff,200);
        assertThat(stored()).isEqualTo(6);
        assertThat(count("notice_message")).isOne();
        String content = db.queryForObject("SELECT content FROM notice_message",String.class);
        assertThat(content).contains("01-2-0042","01 号货架第 2 层");
        verify(sms,only()).send(MOBILE,content);
    }

    @Test @DisplayName("TC-A03-02 未绑定上架、拒收与调查排除、移架消息和登录补写")
    void binding() throws Exception {
        String p2 = add("P2");
        add("P3");
        returned(add("P4"));
        assertThat(shelve(p2,2,200).get("appResult").asText()).isEqualTo("PENDING_BINDING");
        assertThat(count("notice_message")).isZero();
        verify(sms,only()).send(eq(MOBILE),contains("取件码"));
        register(MOBILE);
        advance(60);
        submit("sessions",Map.of("mobile",MOBILE,"code",code(MOBILE,"LOGIN")),null,200);
        assertThat(count("parcel WHERE recipient_id IS NOT NULL")).isEqualTo(2);
        assertThat(db.queryForObject("SELECT parcel_id FROM notice_message",String.class)).isEqualTo(p2);
        for (int i=6;i<=9;i++) {
            var input = data("P"+i);
            input.put("recipientMobile",OTHER);
            String id = create(input).get("parcelId").asText();
            if (i==6) db.update("INSERT INTO refusal_request(parcel_id,requested_time,request_source) VALUES (?,now(),0)",id);
            if (i==7 || i==8) db.update("UPDATE parcel SET exception_type=0,exception_status=?,exception_record='待查' WHERE parcel_id=?",i-7,id);
            var result = shelve(id,2,200);
            assertThat(result.path("smsResult").asText()).isEqualTo(i==9?"SENT":"SKIPPED");
            assertThat(result.path("appResult").asText()).isEqualTo(i==9?"PENDING_BINDING":"SKIPPED");
        }
        db.update("UPDATE parcel SET is_occupying=false WHERE waybill_no='P9'");
        db.update("UPDATE shelf_location SET stored_count=stored_count-1 WHERE layer_no=2");
        advance(73*3600);
        String owner = register(OTHER);
        // TC-A03-02，评审 #11：已移架仍按原码展示，位置为超期区。
        var ready = request(get("/api/me/parcels?status=READY"),owner,200);
        assertThat(ready.get("total").asInt()).isEqualTo(4);
        for (var item : ready.get("items")) {
            boolean moved = item.get("waybillNo").asText().equals("P9");
            assertThat(item.path("currentLocation").asText()).isEqualTo(moved ? "超期区" : "01 号货架第 2 层");
            if (moved) assertThat(item.path("pickupCode").asText()).isEqualTo("01-2-0005");
        }
        advance(73*3600+60);
        submit("sessions",Map.of("mobile",OTHER,"code",code(OTHER,"LOGIN")),null,200);
        assertThat(count("parcel WHERE recipient_id IS NOT NULL")).isEqualTo(6);
        assertThat(count("notice_message")).isEqualTo(2);
        assertThat(db.queryForObject("SELECT content FROM notice_message JOIN parcel USING(parcel_id) WHERE waybill_no='P9'",
                String.class)).contains("超期区","01-2-0005");
        verify(sms,times(2)).send(anyString(),contains("取件码"));
    }

    @Test @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("TC-A03-03 App 写入失败回滚，短信异常只记日志")
    void failure(CapturedOutput output) throws Exception {
        db.update("INSERT INTO user_account(mobile) VALUES (?)",MOBILE);
        var id = add("P5");
        db.execute("ALTER TABLE notice_message ADD CONSTRAINT test_fail CHECK(false)");
        try {
            shelve(id,2,500);
            assertThat(count("parcel WHERE shelved_time IS NULL AND NOT is_occupying")).isOne();
            assertThat(stored()).isZero();
            assertThat(count("notice_message")).isZero();
            verifyNoInteractions(sms);
        } finally {
            db.execute("ALTER TABLE notice_message DROP CONSTRAINT test_fail");
        }
        when(sms.send(anyString(),anyString())).thenThrow(new RuntimeException());
        assertThat(shelve(id,2,200).path("smsResult").asText()).isEqualTo("FAILED");
        assertThat(stored()).isOne();
        assertThat(count("notice_message")).isOne();
        assertThat(output.getAll()).contains("短信发送失败或超时");
        shelve(id,2,200);
        verify(sms,only()).send(eq(MOBILE),anyString());
    }

    @Test @DisplayName("TC-A01-01 两台工作台并发登记相同运单只产生一个包裹")
    void concurrentDuplicate() throws Exception {
        var other = submit("operator-sessions",Map.of("operId","OP01","credential","staff-test","workstationId","W2"),
                null,200).get("accessToken").asText();
        var gate = new CyclicBarrier(2);
        var input = data("TEST-RACE");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var calls = List.of(staff,other).stream().map(token -> pool.submit(() -> {
                gate.await(5,TimeUnit.SECONDS);
                return mvc.perform(post("/api/parcels").header("Authorization","Bearer "+token)
                        .contentType("application/json").content(json.writeValueAsBytes(input))).andReturn().getResponse();
            })).toList();
            var a = calls.getFirst().get();
            var b = calls.getLast().get();
            assertThat(List.of(a.getStatus(),b.getStatus())).containsExactlyInAnyOrder(201,409);
            assertThat(json.readTree(a.getContentAsByteArray()).get("parcel"))
                    .isEqualTo(json.readTree(b.getContentAsByteArray()).get("parcel"));
            assertThat(count("parcel")).isOne();
        }
    }

    @Test @DisplayName("TC-A03-03 短信返回失败和超时均保留上架且不重发")
    void timeout() throws Exception {
        when(sms.send(eq(MOBILE),anyString())).thenReturn(false).thenAnswer(call -> {
            Thread.sleep(5000);
            return true;
        });
        for (String bill : List.of("SMS-FAIL","SMS-TIMEOUT")) {
            String id = add(bill);
            assertThat(shelve(id,2,200).path("smsResult").asText()).isEqualTo("FAILED");
            assertThat(shelve(id,2,200).path("smsResult").asText()).isEqualTo("SKIPPED");
        }
        assertThat(stored()).isEqualTo(2);
        verify(sms,times(2)).send(eq(MOBILE),anyString());
    }
}
