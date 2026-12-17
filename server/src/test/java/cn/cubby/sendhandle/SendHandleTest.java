package cn.cubby.sendhandle;

import cn.cubby.AcceptanceTest;
import cn.cubby.common.external.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class SendHandleTest extends AcceptanceTest {
    @MockitoBean PaymentService payment;
    @MockitoBean WaybillService waybill;
    @MockitoBean TrackingService tracking;
    @Autowired JwtEncoder encoder;
    String staff, owner, other;
    static final String ROOT = "/api/send-orders/";
    static final String MOBILE = "13800000000";
    static final BigDecimal TWELVE = new BigDecimal("12.00");
    static final Map<String, Object> COLLECT = Map.of("carrierName", "EMS", "waybillNo", "X1", "received", true);

    @BeforeEach
    void fixtures() {
        db.execute("TRUNCATE tariff_standard CASCADE");
        db.update("INSERT INTO user_account(user_id,mobile) VALUES ('u1','13800000001'),('u2','13800000002')");
        staff = session("OP01", true);
        owner = session("u1", false);
        other = session("u2", false);
    }

    private String session(String id, boolean operator) {
        var sid = UUID.randomUUID();
        var role = operator ? "OPERATOR" : "USER";
        var issued = LocalDateTime.ofInstant(start, clock.getZone());
        db.update("""
                INSERT INTO auth_session(session_id,subject_type,user_id,oper_id,workstation_id,issued_time,expire_time)
                VALUES (?,?,?,?,?,?,?)
                """, sid, role, operator ? null : id, operator ? id : null, operator ? "E1" : null, issued, issued.plusHours(12));
        var claims = JwtClaimsSet.builder().subject(id).issuedAt(start).expiresAt(start.plusSeconds(43200))
                .claim("purpose","LOGIN").claim("role",role).claim("sid",sid.toString()).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    private void order(String id, boolean arrived) {
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,item_type,sender_name,sender_mobile,
                  receiver_name,receiver_mobile,receiver_address,send_code,order_time,arrival_limit_hours,arrival_deadline,arrival_time)
                VALUES (?,'u1','EMS','文件','甲',?,'丙','13900000000','浙江省杭州市西湖区1号',?,
                  '2026-05-31 18:00',24,'2026-06-01 18:00',?)
                """, id, MOBILE, "JS" + id, arrived ? LocalDateTime.of(2026,6,1,9,0) : null);
    }

    private void priced(String id) {
        order(id, true);
        db.update("UPDATE send_order SET identity_result=1,inspection_result=1,actual_weight=2.35,actual_fee=12 WHERE order_id=?", id);
    }

    private void paid(String id, String bill) {
        priced(id);
        db.update("UPDATE send_order SET order_status=1,pay_time='2026-06-01 10:00',waybill_no=? WHERE order_id=?", bill, id);
    }

    private void originalTariff() {
        db.update("""
                INSERT INTO tariff_standard(carrier_name,apply_condition,billing_rule,is_enabled) VALUES
                ('中通快递','{"region":"浙江省","itemType":"文件"}',
                 '{"mode":"STEP","firstKg":"1.000","firstPrice":"8.00","stepKg":"1.000","stepPrice":"2.00"}',false),
                ('中通快递','{"region":"浙江省","itemType":"文件"}','{"mode":"FIXED","price":"10.00"}',true)
                """);
        db.update("""
                UPDATE send_order SET tariff_id=(SELECT tariff_id FROM tariff_standard WHERE NOT is_enabled),
                  carrier_name='中通快递',estimated_fee=8 WHERE order_id='A'
                """);
    }

    private Map<String,Object> snapshot() {
        return db.queryForMap("SELECT * FROM send_order WHERE order_id='A'");
    }

    private int notices() {
        return db.queryForObject("SELECT count(*) FROM notice_message", Integer.class);
    }

    private String notice() {
        assertThat(notices()).isOne();
        return db.queryForObject("SELECT content FROM notice_message WHERE recipient_id='u1' AND order_id='A'", String.class);
    }

    private JsonNode postOrder(String path, Object input, int status) throws Exception {
        return submit("send-orders/" + path, input, staff, status);
    }

    private JsonNode charge(String weight, String fee, int status) throws Exception {
        return postOrder("A/inspection", Map.of("identityResult",1,"inspectionResult",1,
                "actualWeight",weight,"actualFee",fee), status);
    }

    private JsonNode pay(String id, String user, int status) throws Exception {
        return request(post(ROOT + id + "/payment"), user, status);
    }

    private JsonNode label(String id, int status) throws Exception {
        return request(post(ROOT + id + "/label"), staff, status);
    }

    private void error(JsonNode response, String code) {
        assertThat(response.path("code").asText()).isEqualTo(code);
    }

    private void failNotice() {
        db.execute("ALTER TABLE notice_message ADD CONSTRAINT e_fail CHECK (false) NOT VALID");
    }

    @Test @DisplayName("TC-E01-01 现场验视拒收")
    void reject() throws Exception {
        order("A", true);
        var result = postOrder("A/inspection", Map.of("identityResult",1,"inspectionResult",0,"actualFee","8"), 200);
        assertThat(result.path("orderStatus").asInt()).isEqualTo(4);
        assertThat(result.path("identityResult").asInt()).isOne();
        assertThat(result.get("inspectionResult").asInt()).isZero();
        error(charge("1","8",409), "STATUS_CONFLICT");
        error(pay("A",owner,409), "NOT_PAYABLE");
        error(label("A",409), "ORDER_REJECTED");
        assertThat(snapshot()).containsEntry("actual_weight",null).containsEntry("actual_fee",null)
                .containsEntry("pay_time",null).containsEntry("waybill_no",null);
        assertThat(notices()).isZero();
        verifyNoInteractions(payment, waybill);
    }

    @Test @DisplayName("TC-E01-02 首次扫码与实名复核")
    void arrival() throws Exception {
        order("A", false);
        order("B", false);
        var scan = Map.of("sendCode","JSA");
        advance(8*3600-1);
        error(submit("send-orders/arrivals", scan, owner,403),"SEND_FORBIDDEN");
        error(postOrder("arrivals",Map.of("sendCode","JS"),404),"SEND_CODE_NOT_FOUND");
        error(charge("1","8",409),"NOT_ARRIVED");
        var result = assertTimeout(Duration.ofSeconds(2), () -> postOrder("arrivals",scan,200));
        assertThat(result.path("arrivalTime").asText()).isEqualTo("2026-06-01T17:59:59+08:00");
        var failed = postOrder("A/inspection",Map.of("identityResult",0,"inspectionResult",1,"actualFee","-1"),200);
        assertThat(failed.get("identityResult").asInt()).isZero();
        assertThat(failed.get("orderStatus").asInt()).isZero();
        assertThat(snapshot()).containsEntry("inspection_result",null).containsEntry("actual_fee",null)
                .containsEntry("actual_weight",null);
        advance(8*3600);
        error(postOrder("arrivals",Map.of("sendCode","JSB"),409),"ARRIVAL_EXPIRED");
        assertThat(db.queryForObject("SELECT arrival_time FROM send_order WHERE order_id='B'",LocalDateTime.class)).isNull();
        assertThat(postOrder("arrivals",scan,200).get("arrivalTime")).isEqualTo(result.get("arrivalTime"));
        assertThat(charge("1","8",200).get("arrivalTime")).isEqualTo(result.get("arrivalTime"));
    }

    @Test @DisplayName("TC-E01-03 计费校验与消息原子提交")
    void inspection() throws Exception {
        order("A",true);
        originalTariff();
        error(charge("2.35","10.00",400),"INVALID_CHARGE");
        for (var kg : List.of("0","1.0001","1e0")) error(charge(kg,"8",400),"INVALID_CHARGE");
        for (var fee : List.of("0","-1","1.001")) error(charge("1",fee,400),"INVALID_CHARGE");
        error(postOrder("A/inspection",Map.of("identityResult",1.5),400),"INVALID_INSPECTION");
        assertThat(notices()).isZero();
        failNotice();
        try {
            error(charge("2.35","12",500),"SUBMIT_FAILED");
            assertThat(snapshot()).containsEntry("actual_fee",null).containsEntry("identity_result",null)
                    .containsEntry("arrival_time",java.sql.Timestamp.valueOf("2026-06-01 09:00:00"));
        } finally {
            db.execute("ALTER TABLE notice_message DROP CONSTRAINT e_fail");
        }
        var result = charge("2.35","12",200);
        assertThat(result.get("orderStatus").asInt()).isZero();
        assertThat(result.get("actualWeight").asText()).isEqualTo("2.350");
        assertThat(result.get("actualFee").asText()).isEqualTo("12.00");
        var repeated = charge("1","10",409);
        error(repeated, "ALREADY_PRICED");
        assertThat(repeated.get("actualFee")).isEqualTo(result.get("actualFee"));
        assertThat(notice()).contains("A","12.00");
    }

    @Test @DisplayName("TC-E02-01 本人同步支付与失败重试")
    void retry() throws Exception {
        priced("A");
        originalTariff();
        order("B",true);
        error(pay("A",staff,403),"SEND_FORBIDDEN");
        error(pay("A",other,404),"ORDER_INACCESSIBLE");
        error(pay("B",owner,409),"NOT_PRICED");
        verifyNoInteractions(payment);
        when(payment.createPayment("A",TWELVE)).thenReturn("", "mock-payment-A");
        error(pay("A",owner,503),"PAYMENT_FAILED");
        assertThat(snapshot()).containsEntry("order_status",0).containsEntry("pay_time",null).containsEntry("actual_fee",TWELVE);
        advance(300);
        var result = pay("A",owner,200);
        assertThat(result.get("orderStatus").asInt()).isOne();
        assertThat(result.get("payTime").asText()).isEqualTo("2026-06-01T10:05:00+08:00");
        verify(payment,times(2)).createPayment("A",TWELVE);
        when(waybill.requestNumber("中通快递","A")).thenReturn("MOCK-A");
        label("A",200);
    }

    @Test @DisplayName("TC-E02-02 重复支付与并发提交")
    void simultaneous() throws Exception {
        priced("A");
        paid("B","Y1");
        db.update("UPDATE send_order SET order_status=2,collect_time=pay_time WHERE order_id='B'");
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(payment.createPayment("A",TWELVE)).thenAnswer(call -> {
            locked.countDown();
            assertThat(release.await(5,TimeUnit.SECONDS)).isTrue();
            return "ok";
        });
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> pay("A",owner,200));
            assertThat(locked.await(5,TimeUnit.SECONDS)).isTrue();
            var next = pool.submit(() -> pay("A",owner,200));
            try {
                assertThatThrownBy(() -> next.get(150,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                verify(payment).createPayment("A",TWELVE);
            } finally {
                release.countDown();
            }
            var paid = first.get();
            var repeated = next.get();
            assertThat(paid.get("repeated").asBoolean()).isFalse();
            assertThat(repeated.get("repeated").asBoolean()).isTrue();
            assertThat(repeated.get("orderStatus").asInt()).isOne();
            assertThat(repeated.get("payTime")).isEqualTo(paid.get("payTime"));
        }
        var result = pay("B",owner,200);
        assertThat(result.get("orderStatus").asInt()).isEqualTo(2);
        assertThat(result.get("payTime").asText()).isEqualTo("2026-06-01T10:00:00+08:00");
        assertThat(result.get("repeated").asBoolean()).isTrue();
        assertThat(db.queryForObject("SELECT collect_time=pay_time FROM send_order WHERE order_id='B'",Boolean.class)).isTrue();
        verifyNoMoreInteractions(payment);
    }

    @Test @DisplayName("TC-E02-03 小额支付与提交回滚")
    void rollback() throws Exception {
        order("A",true);
        error(charge("0.001","0.00",400),"INVALID_CHARGE");
        assertThat(notices()).isZero();
        charge("0.001","0.07",200);
        assertThat(notice()).contains("0.07");
        var cents = new BigDecimal("0.07");
        when(payment.createPayment("A",cents)).thenReturn("ok");
        db.execute("""
                CREATE OR REPLACE FUNCTION e_fail_payment() RETURNS trigger LANGUAGE plpgsql AS
                $$ BEGIN RAISE EXCEPTION '模拟提交失败'; END; $$
                """);
        db.execute("""
                CREATE CONSTRAINT TRIGGER e_fail AFTER UPDATE ON send_order DEFERRABLE INITIALLY DEFERRED
                FOR EACH ROW EXECUTE FUNCTION e_fail_payment()
                """);
        try {
            error(pay("A",owner,500),"SUBMIT_FAILED");
            assertThat(snapshot()).containsEntry("order_status",0).containsEntry("actual_fee",cents).containsEntry("pay_time",null);
        } finally {
            db.execute("DROP TRIGGER e_fail ON send_order");
            db.execute("DROP FUNCTION e_fail_payment()");
        }
        advance(30);
        var result = pay("A",owner,200);
        assertThat(result.get("payTime").asText()).isEqualTo("2026-06-01T10:00:30+08:00");
        assertThat(result.get("orderStatus").asInt()).isOne();
        verify(payment,times(2)).createPayment("A",cents);
    }

    @Test @DisplayName("TC-E03-01 模拟取号重试和原面单补打")
    void reprint() throws Exception {
        paid("A",null);
        db.update("UPDATE send_order SET carrier_name='中通快递'");
        when(waybill.requestNumber("中通快递","A")).thenThrow(new IllegalStateException()).thenReturn(" MOCK-A ");
        error(label("A",503),"WAYBILL_FAILED");
        assertThat(snapshot()).containsEntry("waybill_no",null);
        var first = label("A",200);
        assertThat(first.get("waybillNo").asText()).isEqualTo("MOCK-A");
        assertThat(snapshot()).containsEntry("order_status",1).containsEntry("waybill_no","MOCK-A");
        assertThat(first.get("senderName").asText()).isEqualTo("甲");
        assertThat(first.get("senderMobile").asText()).isEqualTo(MOBILE);
        assertThat(first.get("receiverName").asText()).isEqualTo("丙");
        assertThat(first.get("receiverMobile").asText()).isEqualTo("13900000000");
        assertThat(first.get("receiverAddress").asText()).isEqualTo("浙江省杭州市西湖区1号");
        assertThat(label("A",200)).isEqualTo(first);
        postOrder("A/collection",Map.of("carrierName","中通快递","waybillNo","MOCK-A","received",true),200);
        var collected = snapshot();
        advance(60);
        assertThat(label("A",200)).isEqualTo(first);
        assertThat(snapshot()).isEqualTo(collected);
        verify(waybill,times(2)).requestNumber("中通快递","A");
    }

    @Test @DisplayName("TC-E03-02 取号状态与运单冲突")
    void conflicts() throws Exception {
        priced("A");
        order("B",true);
        order("C",true);
        paid("D",null);
        paid("E","Z100");
        db.update("UPDATE send_order SET carrier_name='中通快递'");
        db.update("UPDATE send_order SET order_status=3,cancel_reason=0 WHERE order_id='B'");
        db.update("UPDATE send_order SET order_status=4,identity_result=1,inspection_result=0 WHERE order_id='C'");
        error(label("A",409),"NOT_PAID");
        error(label("B",409),"ORDER_CANCELLED");
        error(label("C",409),"ORDER_REJECTED");
        verifyNoInteractions(waybill);
        when(waybill.requestNumber("中通快递","D")).thenReturn(" ","Z100");
        error(label("D",409),"INVALID_WAYBILL");
        error(label("D",409),"INVALID_WAYBILL");
        assertThat(db.queryForObject("SELECT order_id FROM send_order WHERE waybill_no IS NOT NULL",String.class)).isEqualTo("E");
    }

    @Test @DisplayName("TC-E03-03 面单首次打印人工抽查")
    void sample() throws Exception {
        // 自动验收首打与补打的数据边界。纸质面单、扫码枪、打印结果人工登记和真机操作留给系统测试。
        for (int i = 0; i < 100; i++) {
            paid("P" + i, "X" + i);
            assertThat(label("P" + i,200).get("waybillNo").asText()).isEqualTo("X" + i);
        }
        var before = request(get(ROOT + "daily?date=2026-06-01"),staff,200);
        assertThat(label("P0",200).get("waybillNo").asText()).isEqualTo("X0");
        var after = request(get(ROOT + "daily?date=2026-06-01"),staff,200);
        assertThat(after).isEqualTo(before);
        assertThat(after.size()).isEqualTo(4);
        for (String field : List.of("arrived","income","rejectRate","timelyRate")) assertThat(after.has(field)).isTrue();
        verifyNoInteractions(waybill);
    }

    @Test @DisplayName("TC-E04-01 交接确认和重复扫码")
    void handover() throws Exception {
        paid("A","X1");
        advance(3600);
        error(postOrder("A/collection",Map.of("carrierName","中通快递","waybillNo","X1","received",true),409),"WAYBILL_MISMATCH");
        error(postOrder("A/collection",Map.of("carrierName","EMS","waybillNo","X1","received",false),409),"HANDOVER_INCOMPLETE");
        assertThat(snapshot()).containsEntry("order_status",1).containsEntry("collect_time",null);
        verifyNoInteractions(sms);
        var result = postOrder("A/collection",COLLECT,200);
        assertThat(result.get("sms").asText()).isEqualTo("SENT");
        assertThat(result.get("collectTime").asText()).isEqualTo("2026-06-01T11:00:00+08:00");
        assertThat(snapshot()).containsEntry("order_status",2).containsEntry("pay_time",java.sql.Timestamp.valueOf("2026-06-01 10:00:00"));
        advance(3660);
        var repeat = postOrder("A/collection",COLLECT,200);
        assertThat(repeat.get("sms").asText()).isEqualTo("REPEATED");
        assertThat(repeat.get("collectTime")).isEqualTo(result.get("collectTime"));
        assertThat(notice()).contains("EMS","X1");
        verify(sms).send(MOBILE,notice());
        verifyNoMoreInteractions(sms);
    }

    @Test @DisplayName("TC-E04-02 短信异常与本人物流查询")
    void timeout() throws Exception {
        paid("A","X1");
        priced("B");
        failNotice();
        try {
            error(postOrder("A/collection",COLLECT,500),"SUBMIT_FAILED");
            assertThat(snapshot()).containsEntry("order_status",1).containsEntry("collect_time",null);
            assertThat(notices()).isZero();
            verifyNoInteractions(sms);
        } finally {
            db.execute("ALTER TABLE notice_message DROP CONSTRAINT e_fail");
        }
        doAnswer(call -> { Thread.sleep(5000); return true; }).when(sms).send(eq(MOBILE),anyString());
        var result = assertTimeout(Duration.ofSeconds(2), () -> postOrder("A/collection",COLLECT,200));
        assertThat(result.get("sms").asText()).isEqualTo("FAILED");
        assertThat(snapshot()).containsEntry("order_status",2);
        assertThat(postOrder("A/collection",COLLECT,200).get("sms").asText()).isEqualTo("REPEATED");
        verify(sms).send(MOBILE,notice());
        error(request(get(ROOT + "A/tracking"),other,404),"ORDER_INACCESSIBLE");
        error(request(get(ROOT + "B/tracking"),owner,409),"NOT_COLLECTED");
        verifyNoInteractions(tracking);
        when(tracking.query("EMS","X1")).thenReturn(List.of("已发出")).thenReturn(List.of()).thenThrow(new IllegalStateException());
        for (String state : List.of("OK","EMPTY","UNAVAILABLE")) {
            var info = request(get(ROOT + "A/tracking"),owner,200);
            assertThat(info.get("trackingStatus").asText()).isEqualTo(state);
            assertThat(info.get("orderStatus").asInt()).isEqualTo(2);
            assertThat(info.get("waybillNo").asText()).isEqualTo("X1");
            if (state.equals("OK")) assertThat(info.at("/events/0").asText()).isEqualTo("已发出");
            else assertThat(info.get("events").size()).isZero();
        }
        verify(tracking,times(3)).query("EMS","X1");
    }

    @Test @DisplayName("TC-E04-03 交接台账与跨日统计")
    void daily() throws Exception {
        order("A",true);
        paid("B","Q1");
        paid("C","Q2");
        priced("D");
        db.update("""
                UPDATE send_order SET order_time='2026-06-16 18:00',arrival_deadline='2026-06-17 18:00',
                    arrival_time='2026-06-17 10:00',pay_time=CASE WHEN order_status=1 THEN timestamp '2026-06-17 12:00' END
                """);
        db.update("UPDATE send_order SET order_status=4,identity_result=1,inspection_result=0 WHERE order_id='A'");
        db.update("UPDATE send_order SET order_status=2,collect_time='2026-06-18 12:00' WHERE order_id='B'");
        db.update("""
                UPDATE send_order SET order_status=2,arrival_time='2026-06-17 13:00',pay_time='2026-06-17 13:00',
                    actual_fee=8,collect_time='2026-06-18 13:00:01' WHERE order_id='C'
                """);
        postOrder("D/cancellation",Map.of(),200);
        for (int page = 1; page <= 2; page++) {
            var rows = request(get(ROOT + "ledger?carrierName=EMS&status=2&collectDate=2026-06-18&keyword=Q&pageSize=1&page=" + page),staff,200);
            assertThat(rows.get("total").asInt()).isEqualTo(2);
            assertThat(rows.at("/items/0/waybillNo").asText()).isEqualTo(page == 1 ? "Q2" : "Q1");
        }
        var daily = request(get(ROOT + "daily?date=2026-06-17"),staff,200);
        assertThat(daily.get("arrived").asInt()).isEqualTo(4);
        assertThat(daily.get("income").asText()).isEqualTo("20.00");
        assertThat(daily.get("rejectRate").asDouble()).isEqualTo(0.25);
        assertThat(daily.get("timelyRate").asDouble()).isEqualTo(0.5);
        var empty = request(get(ROOT + "daily?date=2026-06-18"),staff,200);
        assertThat(empty.get("timelyRate").isNull()).isTrue();
        assertThat(empty.get("rejectRate").isNull()).isTrue();
        error(request(get(ROOT + "ledger?pageSize=101"),staff,400),"INVALID_QUERY");
    }

    @Test
    void cancellationRechecksTheLockedOrder() throws Exception {
        order("A",false);
        error(postOrder("A/cancellation",Map.of(),409),"ONSITE_ONLY");
        postOrder("arrivals",Map.of("sendCode","JSA"),200);
        postOrder("A/cancellation",Map.of(),200);
        assertThat(postOrder("A/cancellation",Map.of(),200).get("repeated").asBoolean()).isTrue();
        error(charge("1","1",409),"STATUS_CONFLICT");
        error(pay("A",owner,409),"NOT_PAYABLE");
        verifyNoInteractions(payment);
        paid("B",null);
        error(postOrder("B/cancellation",Map.of(),409),"PAID_OFFLINE");
        assertThat(notices()).isZero();
    }

    @Test
    void originalFixedRuleAndNoticeOwnership() throws Exception {
        order("A",true);
        originalTariff();
        db.update("UPDATE tariff_standard SET billing_rule='{}' WHERE NOT is_enabled");
        error(charge("1","8",400),"INVALID_CHARGE");
        db.update("""
                UPDATE tariff_standard SET billing_rule='{"mode":"FIXED","price":"8.00"}' WHERE NOT is_enabled
                """);
        error(charge("1.001","10",400),"INVALID_CHARGE");
        db.update("""
                INSERT INTO notice_message(event_key,recipient_id,order_id,title,content)
                VALUES ('SEND_PAYMENT_DUE:A','u2','A','寄件待支付','订单 A 应付运费 8.00 元')
                """);
        error(charge("1.001","8",500),"SUBMIT_FAILED");
        assertThat(snapshot()).containsEntry("actual_fee",null);
        db.update("UPDATE notice_message SET recipient_id='u1'");
        charge("1.001","8",200);
        assertThat(notice()).contains("8.00");
    }
}
