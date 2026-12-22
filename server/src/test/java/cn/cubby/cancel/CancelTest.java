package cn.cubby.cancel;

import cn.cubby.AcceptanceTest;
import cn.cubby.common.JobSchedule;
import cn.cubby.common.external.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class CancelTest extends AcceptanceTest {
    @MockitoBean PaymentService payment;
    @MockitoBean WaybillService waybill;
    @MockitoBean TrackingService tracking;
    @Autowired JwtEncoder encoder;
    @Autowired ApplicationEventPublisher events;
    @Autowired DataSource dataSource;

    static final String ROOT = "/api/send-orders/";
    static final String MOBILE = "13800000000";
    static final BigDecimal TWELVE = new BigDecimal("12.00");
    static final LocalDateTime BASE = LocalDateTime.of(2026, 6, 1, 9, 0);
    static final LocalDateTime NOW = LocalDateTime.of(2026, 6, 1, 10, 0);

    String staff, owner, other;

    @BeforeEach
    void fixtures() {
        db.update("INSERT INTO user_account(user_id,mobile) VALUES ('u1','13800000001'),('u2','13800000002')");
        staff = session("OP01", true);
        owner = session("u1", false);
        other = session("u2", false);
    }

    private String session(String id, boolean operator) {
        var sid = UUID.randomUUID();
        var role = operator ? "OPERATOR" : "USER";
        var issuedAt = clock.instant();
        var issued = LocalDateTime.ofInstant(issuedAt, clock.getZone());
        db.update("DELETE FROM auth_session WHERE oper_id=? OR user_id=?", operator ? id : null, operator ? null : id);
        db.update("""
                INSERT INTO auth_session(session_id,subject_type,user_id,oper_id,workstation_id,issued_time,expire_time)
                VALUES (?,?,?,?,?,?,?)
                """, sid, role, operator ? null : id, operator ? id : null, operator ? "E1" : null, issued, issued.plusHours(12));
        var claims = JwtClaimsSet.builder().subject(id).issuedAt(issuedAt).expiresAt(issuedAt.plusSeconds(43200))
                .claim("purpose", "LOGIN").claim("role", role).claim("sid", sid.toString()).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    private void order(String id, String sender, LocalDateTime orderTime, int hours) {
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,item_type,sender_name,sender_mobile,
                  receiver_name,receiver_mobile,receiver_address,send_code,order_time,arrival_limit_hours,arrival_deadline)
                VALUES (?,?,'EMS','文件','甲',?,'丙','13900000000','浙江省杭州市西湖区1号',?,?,?,?)
                """, id, sender, MOBILE, "JS" + id, orderTime, hours, orderTime.plusHours(hours));
    }

    private void identityFailed(String id, LocalDateTime arrival) {
        db.update("UPDATE send_order SET arrival_time=?,identity_result=0 WHERE order_id=?", arrival, id);
    }

    private void priced(String id, LocalDateTime arrival, String weight, String fee) {
        db.update("""
                UPDATE send_order SET arrival_time=?,identity_result=1,inspection_result=1,actual_weight=?,actual_fee=?
                WHERE order_id=?
                """, arrival, new BigDecimal(weight), new BigDecimal(fee), id);
    }

    private void paid(String id, LocalDateTime arrival, LocalDateTime pay, String bill, String weight, String fee) {
        priced(id, arrival, weight, fee);
        db.update("""
                UPDATE send_order SET order_status=1,pay_time=?,waybill_no=? WHERE order_id=?
                """, pay, bill, id);
    }

    private void collected(String id, LocalDateTime arrival, LocalDateTime pay, LocalDateTime collect,
                           String bill, String weight, String fee) {
        paid(id, arrival, pay, bill, weight, fee);
        db.update("UPDATE send_order SET order_status=2,collect_time=? WHERE order_id=?", collect, id);
    }

    private void rejected(String id, LocalDateTime arrival) {
        db.update("""
                UPDATE send_order SET order_status=4,arrival_time=?,identity_result=1,inspection_result=0
                WHERE order_id=?
                """, arrival, id);
    }

    private void advanceTo(LocalDateTime shanghai) {
        advance((int) Duration.between(NOW, shanghai).getSeconds());
    }

    private JsonNode cancel(String id, String token, int status) throws Exception {
        return request(post(ROOT + id + "/cancellation"), token, status);
    }

    private JsonNode pay(String id, String token, int status) throws Exception {
        return request(post(ROOT + id + "/payment"), token, status);
    }

    private int status(String id) {
        return db.queryForObject("SELECT order_status FROM send_order WHERE order_id=?", Integer.class, id);
    }

    private Integer reason(String id) {
        return db.queryForObject("SELECT cancel_reason FROM send_order WHERE order_id=?", Integer.class, id);
    }

    private LocalDateTime arrival(String id) {
        return db.queryForObject("SELECT arrival_time FROM send_order WHERE order_id=?", LocalDateTime.class, id);
    }

    private LocalDateTime payTime(String id) {
        return db.queryForObject("SELECT pay_time FROM send_order WHERE order_id=?", LocalDateTime.class, id);
    }

    private LocalDateTime collectTime(String id) {
        return db.queryForObject("SELECT collect_time FROM send_order WHERE order_id=?", LocalDateTime.class, id);
    }

    private int notices() {
        return db.queryForObject("SELECT count(*) FROM notice_message", Integer.class);
    }

    private int notices(String orderId) {
        return db.queryForObject("SELECT count(*) FROM notice_message WHERE order_id=?", Integer.class, orderId);
    }

    private String noticeContent(String orderId) {
        return db.queryForObject("SELECT content FROM notice_message WHERE order_id=?", String.class, orderId);
    }

    private void scan() {
        events.publishEvent(new JobSchedule.OrderTimeoutScan());
    }

    private void waitForWaiters(int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        int count = 0;
        while (System.nanoTime() < deadline) {
            count = db.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class);
            if (count >= expected) return;
            Thread.sleep(20);
        }
        throw new AssertionError("等待数据库行锁的请求数不足，期望 " + expected + "，实际 " + count);
    }

    private Connection holdLock(String orderId, LocalDateTime arrival) throws Exception {
        Connection connection = dataSource.getConnection();
        connection.setAutoCommit(false);
        try {
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT order_id FROM send_order WHERE order_id=? FOR UPDATE")) {
                select.setString(1, orderId);
                try (var rs = select.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                }
            }
            if (arrival != null) {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE send_order SET arrival_time=? WHERE order_id=?")) {
                    update.setObject(1, arrival);
                    update.setString(2, orderId);
                    assertThat(update.executeUpdate()).isOne();
                }
            }
            return connection;
        } catch (Exception failure) {
            connection.rollback();
            connection.close();
            throw failure;
        }
    }

    @Test
    @DisplayName("TC-H01-01 已支付、已揽收和已拒收订单不能取消")
    void paidCollectedRejected() throws Exception {
        order("TEST-H01", "u1", BASE, 24);
        paid("TEST-H01", BASE.plusMinutes(5), BASE.plusMinutes(10), "W-H01", "1.000", "8.00");
        order("H2", "u1", BASE, 24);
        collected("H2", BASE.plusMinutes(5), BASE.plusMinutes(10), BASE.plusMinutes(20), "W-H2", "1.000", "8.00");
        order("H4", "u1", BASE, 24);
        rejected("H4", BASE.plusMinutes(5));

        var paid = cancel("TEST-H01", owner, 409);
        assertThat(paid.path("code").asText()).isEqualTo("PAID_OFFLINE");
        assertThat(paid.path("message").asText()).isEqualTo("请联系工作人员线下处理");
        assertThat(status("TEST-H01")).isOne();
        assertThat(reason("TEST-H01")).isNull();
        assertThat(payTime("TEST-H01")).isEqualTo(BASE.plusMinutes(10));
        var waiting = request(get(ROOT + "ledger?status=1"), staff, 200);
        assertThat(waiting.path("items").toString()).contains("TEST-H01");

        var collected = cancel("H2", owner, 409);
        assertThat(collected.path("code").asText()).isEqualTo("ALREADY_COLLECTED");
        assertThat(collected.path("message").asText()).isEqualTo("订单已揽收，无法取消！");
        assertThat(status("H2")).isEqualTo(2);
        assertThat(reason("H2")).isNull();
        assertThat(collectTime("H2")).isEqualTo(BASE.plusMinutes(20));

        var rejected = cancel("H4", owner, 409);
        assertThat(rejected.path("code").asText()).isEqualTo("ALREADY_REJECTED");
        assertThat(rejected.path("message").asText()).isEqualTo("订单已拒收，无需取消！");
        assertThat(status("H4")).isEqualTo(4);
        assertThat(reason("H4")).isNull();
        assertThat(notices()).isZero();
        verifyNoInteractions(sms, payment);
    }

    @Test
    @DisplayName("TC-H01-02 已到站主动取消、权限与重复申请")
    void arrivedCancelAndRepeat() throws Exception {
        LocalDateTime arrived = BASE.plusMinutes(5);
        order("H5", "u1", BASE, 24);
        priced("H5", arrived, "1.000", "8.000");

        var hidden = cancel("H5", other, 404);
        assertThat(hidden.path("code").asText()).isEqualTo("ORDER_INACCESSIBLE");
        assertThat(hidden.path("message").asText()).isEqualTo("无法访问该订单！");
        assertThat(hidden.toString()).doesNotContain("H5");
        assertThat(status("H5")).isZero();
        assertThat(reason("H5")).isNull();

        var result = assertTimeout(Duration.ofSeconds(2), () -> cancel("H5", owner, 200));
        assertThat(result.path("orderId").asText()).isEqualTo("H5");
        assertThat(result.path("orderStatus").asInt()).isEqualTo(3);
        assertThat(result.path("cancelReason").asInt()).isZero();
        assertThat(result.path("repeated").asBoolean()).isFalse();
        assertThat(status("H5")).isEqualTo(3);
        assertThat(reason("H5")).isZero();
        assertThat(arrival("H5")).isEqualTo(arrived);
        assertThat(db.queryForObject("SELECT identity_result FROM send_order WHERE order_id='H5'", Integer.class)).isOne();
        assertThat(db.queryForObject("SELECT inspection_result FROM send_order WHERE order_id='H5'", Integer.class)).isOne();
        assertThat(db.queryForObject("SELECT actual_weight FROM send_order WHERE order_id='H5'", BigDecimal.class))
                .isEqualByComparingTo("1.000");
        assertThat(db.queryForObject("SELECT actual_fee FROM send_order WHERE order_id='H5'", BigDecimal.class))
                .isEqualByComparingTo("8.00");
        assertThat(payTime("H5")).isNull();

        var repeated = cancel("H5", owner, 200);
        assertThat(repeated.path("orderId").asText()).isEqualTo("H5");
        assertThat(repeated.path("orderStatus").asInt()).isEqualTo(3);
        assertThat(repeated.path("cancelReason").asInt()).isZero();
        assertThat(repeated.path("repeated").asBoolean()).isTrue();

        var rescan = submit("send-orders/arrivals", Map.of("sendCode", "JSH5"), staff, 409);
        assertThat(rescan.path("code").asText()).isEqualTo("STATUS_CONFLICT");
        assertThat(status("H5")).isEqualTo(3);
        assertThat(reason("H5")).isZero();
        assertThat(arrival("H5")).isEqualTo(arrived);
        assertThat(notices()).isZero();
        verifyNoInteractions(sms, payment);
    }

    @Test
    @DisplayName("TC-H01-03 付款与现场取消竞争")
    void paymentAndCancelRace() throws Exception {
        order("H6", "u1", BASE, 24);
        priced("H6", BASE.plusMinutes(5), "1.000", "12.00");
        order("H7", "u1", BASE, 24);
        priced("H7", BASE.plusMinutes(5), "1.000", "12.00");
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(payment.createPayment("H6", TWELVE)).thenAnswer(call -> {
            locked.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return "mock-payment-H6";
        });
        var h7 = holdLock("H7", null);

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                var paying = pool.submit(() -> pay("H6", owner, 200));
                assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
                var cancelling = pool.submit(() -> cancel("H6", staff, 409));
                assertThatThrownBy(() -> cancelling.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                release.countDown();
                var paid = paying.get(5, TimeUnit.SECONDS);
                var cancelled = cancelling.get(5, TimeUnit.SECONDS);
                assertThat(paid.path("orderStatus").asInt()).isOne();
                assertThat(paid.path("payTime").isNull()).isFalse();
                assertThat(cancelled.path("code").asText()).isEqualTo("PAID_OFFLINE");
                assertThat(status("H6")).isOne();
                assertThat(reason("H6")).isNull();
                assertThat(payTime("H6")).isNotNull();
                verify(payment, times(1)).createPayment("H6", TWELVE);

                var cancelFirst = pool.submit(() -> cancel("H7", staff, 200));
                waitForWaiters(1);
                var payLater = pool.submit(() -> pay("H7", owner, 409));
                waitForWaiters(2);
                h7.commit();
                h7.close();
                var cancelledFirst = cancelFirst.get(5, TimeUnit.SECONDS);
                var notPayable = payLater.get(5, TimeUnit.SECONDS);
                assertThat(cancelledFirst.path("orderStatus").asInt()).isEqualTo(3);
                assertThat(cancelledFirst.path("cancelReason").asInt()).isZero();
                assertThat(cancelledFirst.path("repeated").asBoolean()).isFalse();
                assertThat(notPayable.path("code").asText()).isEqualTo("NOT_PAYABLE");
                assertThat(notPayable.path("orderStatus").asInt()).isEqualTo(3);
                assertThat(status("H7")).isEqualTo(3);
                assertThat(reason("H7")).isZero();
                assertThat(payTime("H7")).isNull();
                verify(payment, never()).createPayment(eq("H7"), any());
                assertThat(notices()).isZero();
                verifyNoInteractions(sms);
            } finally {
                if (!h7.isClosed()) {
                    try {
                        h7.rollback();
                    } catch (Exception ignored) {
                    }
                    h7.close();
                }
            }
        } finally {
            if (!h7.isClosed()) {
                try {
                    h7.rollback();
                } catch (Exception ignored) {
                }
                h7.close();
            }
        }
    }

    @Test
    @DisplayName("TC-H01-04 柜台未付款退还物品")
    void onsiteCancel() throws Exception {
        order("A", "u1", BASE, 24);
        order("B", "u1", BASE, 24);
        identityFailed("B", BASE.plusMinutes(5));
        order("C", "u1", BASE, 24);
        priced("C", BASE.plusMinutes(5), "1.000", "12.00");
        when(payment.createPayment("C", TWELVE)).thenReturn("");

        var notArrived = cancel("A", staff, 409);
        assertThat(notArrived.path("code").asText()).isEqualTo("ONSITE_ONLY");
        assertThat(notArrived.path("message").asText()).isEqualTo("仅可现场取消已到站订单！");
        assertThat(status("A")).isZero();

        var failedPayment = pay("C", owner, 503);
        assertThat(failedPayment.path("code").asText()).isEqualTo("PAYMENT_FAILED");
        assertThat(status("C")).isZero();
        assertThat(payTime("C")).isNull();

        var b = assertTimeout(Duration.ofSeconds(2), () -> cancel("B", staff, 200));
        var c = assertTimeout(Duration.ofSeconds(2), () -> cancel("C", staff, 200));
        assertThat(b.path("orderStatus").asInt()).isEqualTo(3);
        assertThat(b.path("cancelReason").asInt()).isZero();
        assertThat(c.path("orderStatus").asInt()).isEqualTo(3);
        assertThat(c.path("cancelReason").asInt()).isZero();
        assertThat(status("B")).isEqualTo(3);
        assertThat(reason("B")).isZero();
        assertThat(db.queryForObject("SELECT identity_result FROM send_order WHERE order_id='B'", Integer.class)).isZero();
        assertThat(db.queryForObject("SELECT inspection_result FROM send_order WHERE order_id='B'", Integer.class)).isNull();
        assertThat(status("C")).isEqualTo(3);
        assertThat(reason("C")).isZero();
        assertThat(db.queryForObject("SELECT actual_fee FROM send_order WHERE order_id='C'", BigDecimal.class))
                .isEqualByComparingTo("12.00");
        assertThat(db.queryForObject("SELECT identity_result FROM send_order WHERE order_id='C'", Integer.class)).isOne();
        assertThat(db.queryForObject("SELECT inspection_result FROM send_order WHERE order_id='C'", Integer.class)).isOne();
        assertThat(notices()).isZero();
        verifyNoInteractions(sms);

        var detail = request(get(ROOT + "C"), owner, 200);
        assertThat(detail.path("orderStatus").asInt()).isEqualTo(3);
        assertThat(detail.path("cancelReason").asInt()).isZero();
        var stale = pay("C", owner, 409);
        assertThat(stale.path("code").asText()).isEqualTo("NOT_PAYABLE");
        assertThat(stale.path("orderStatus").asInt()).isEqualTo(3);
        verify(payment, times(1)).createPayment("C", TWELVE);
    }

    @Test
    @DisplayName("TC-H02-01 首次扫码与超时边界")
    void timeoutBoundary() throws Exception {
        LocalDateTime orderTime = LocalDateTime.of(2026, 6, 1, 18, 30);
        LocalDateTime deadline = orderTime.plusHours(24);
        for (String id : List.of("A", "B", "C")) order(id, "u1", orderTime, 24);
        advanceTo(deadline.minusSeconds(1));
        staff = session("OP01", true);
        owner = session("u1", false);

        var arrival = submit("send-orders/arrivals", Map.of("sendCode", "JSA"), staff, 200);
        assertThat(arrival.path("arrivalTime").asText()).startsWith("2026-06-02T18:29:59");
        var inspection = submit("send-orders/A/inspection", Map.of("identityResult", 0), staff, 200);
        assertThat(inspection.path("identityResult").asInt()).isZero();
        assertThat(inspection.path("orderStatus").asInt()).isZero();
        scan();
        assertThat(status("A")).isZero();
        assertThat(arrival("A")).isEqualTo(deadline.minusSeconds(1));
        assertThat(status("B")).isZero();
        assertThat(status("C")).isZero();
        assertThat(reason("B")).isNull();
        assertThat(reason("C")).isNull();
        assertThat(notices()).isZero();
        verifyNoInteractions(sms);

        advanceTo(deadline);
        var late = submit("send-orders/arrivals", Map.of("sendCode", "JSB"), staff, 409);
        assertThat(late.path("code").asText()).isEqualTo("ARRIVAL_EXPIRED");
        assertThat(arrival("B")).isNull();
        scan();
        assertThat(status("A")).isZero();
        assertThat(db.queryForObject("SELECT identity_result FROM send_order WHERE order_id='A'", Integer.class)).isZero();
        for (String id : List.of("B", "C")) {
            assertThat(status(id)).as(id).isEqualTo(3);
            assertThat(reason(id)).as(id).isOne();
            assertThat(arrival(id)).as(id).isNull();
            assertThat(notices(id)).as(id).isOne();
            assertThat(noticeContent(id)).contains(id, "超时", "取消");
        }
        ArgumentCaptor<String> texts = ArgumentCaptor.forClass(String.class);
        verify(sms, times(2)).send(eq(MOBILE), texts.capture());
        assertThat(texts.getAllValues()).anySatisfy(text -> assertThat(text).contains("B", "超时"))
                .anySatisfy(text -> assertThat(text).contains("C", "超时"));

        advanceTo(deadline.plusSeconds(60));
        scan();
        var repeated = cancel("B", owner, 200);
        assertThat(repeated.path("orderStatus").asInt()).isEqualTo(3);
        assertThat(repeated.path("cancelReason").asInt()).isOne();
        assertThat(repeated.path("repeated").asBoolean()).isTrue();
        assertThat(status("A")).isZero();
        assertThat(notices()).isEqualTo(2);
        verify(sms, times(2)).send(eq(MOBILE), anyString());
    }

    @Test
    @DisplayName("TC-H02-02 候选选出后状态改变")
    void candidateStateChanged() throws Exception {
        LocalDateTime orderTime = LocalDateTime.of(2026, 6, 1, 18, 0);
        LocalDateTime deadline = orderTime.plusHours(24);
        order("A", "u1", orderTime, 24);
        order("B", "u1", orderTime, 24);
        advanceTo(deadline.minusSeconds(1));
        Connection holding = holdLock("A", deadline.minusSeconds(1));
        try {
            advanceTo(deadline);
            owner = session("u1", false);
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                var scan = pool.submit(() -> {
                    scan();
                    return null;
                });
                try {
                    waitForWaiters(1);
                    var cancelled = cancel("B", owner, 200);
                    assertThat(cancelled.path("cancelReason").asInt()).isZero();
                    holding.commit();
                    holding.close();
                    scan.get(5, TimeUnit.SECONDS);
                } finally {
                    if (!holding.isClosed()) {
                        try {
                            holding.rollback();
                        } catch (Exception ignored) {
                        }
                        holding.close();
                    }
                }
            }
        } finally {
            if (!holding.isClosed()) {
                try {
                    holding.rollback();
                } catch (Exception ignored) {
                }
                holding.close();
            }
        }
        assertThat(status("A")).isZero();
        assertThat(arrival("A")).isEqualTo(deadline.minusSeconds(1));
        assertThat(reason("A")).isNull();
        assertThat(status("B")).isEqualTo(3);
        assertThat(reason("B")).isZero();
        assertThat(notices()).isZero();
        verifyNoInteractions(sms);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("TC-H02-03 跨批筛查和通知故障")
    void batchesAndNoticeFailures(CapturedOutput output) throws Exception {
        LocalDateTime orderTime = LocalDateTime.of(2026, 6, 1, 10, 0);
        LocalDateTime deadline = orderTime.plusHours(24);
        for (int i = 1; i <= 101; i++) {
            order(String.format("O%03d", i), "u1", orderTime, 24);
        }
        db.execute("ALTER TABLE notice_message ADD CONSTRAINT h_fail CHECK (order_id <> 'O001') NOT VALID");
        doThrow(new IllegalStateException("模拟短信异常"))
                .when(sms).send(eq(MOBILE), argThat(text -> text != null && text.contains("O002")));
        advanceTo(deadline);
        try {
            scan();
        } finally {
            db.execute("ALTER TABLE notice_message DROP CONSTRAINT h_fail");
        }

        assertThat(status("O001")).isZero();
        assertThat(reason("O001")).isNull();
        assertThat(notices("O001")).isZero();
        assertThat(status("O002")).isEqualTo(3);
        assertThat(reason("O002")).isOne();
        assertThat(notices("O002")).isOne();
        assertThat(noticeContent("O002")).contains("O002", "超时");
        assertThat(status("O003")).isEqualTo(3);
        assertThat(status("O101")).isEqualTo(3);
        assertThat(reason("O101")).isOne();
        assertThat(notices("O101")).isOne();
        assertThat(db.queryForObject("SELECT count(*) FROM send_order WHERE order_status=3 AND cancel_reason=1", Integer.class))
                .isEqualTo(100);
        assertThat(notices()).isEqualTo(100);
        verify(sms, times(100)).send(eq(MOBILE), anyString());
        assertThat(output.getAll()).contains("短信发送失败或超时");

        clearInvocations(sms);
        when(sms.send(anyString(), anyString())).thenReturn(true);
        advanceTo(deadline.plusSeconds(60));
        scan();
        assertThat(status("O001")).isEqualTo(3);
        assertThat(reason("O001")).isOne();
        assertThat(notices("O001")).isOne();
        assertThat(noticeContent("O001")).contains("O001", "超时");
        assertThat(db.queryForObject("SELECT count(*) FROM send_order WHERE order_status=3 AND cancel_reason=1", Integer.class))
                .isEqualTo(101);
        assertThat(notices()).isEqualTo(101);
        verify(sms, times(1)).send(eq(MOBILE), argThat(text -> text != null && text.contains("O001")));
        verify(sms, times(1)).send(eq(MOBILE), anyString());
    }

    @Test
    @DisplayName("TC-H02-04 取消记录和超时清单查询")
    void ledgerAndStats() throws Exception {
        LocalDateTime day17Morning = LocalDateTime.of(2026, 5, 31, 9, 0);
        order("A1", "u1", day17Morning, 24);
        order("A0", "u1", day17Morning, 24);
        db.update("UPDATE send_order SET arrival_time=? WHERE order_id='A0'", day17Morning.plusHours(3));
        order("M1", "u1", LocalDateTime.of(2026, 5, 31, 8, 0), 24);
        db.update("UPDATE send_order SET order_status=3,cancel_reason=0 WHERE order_id='M1'");
        order("T1", "u2", LocalDateTime.of(2026, 5, 31, 10, 0), 24);
        db.update("UPDATE send_order SET order_status=3,cancel_reason=1 WHERE order_id='T1'");
        order("T2", "u2", LocalDateTime.of(2026, 5, 31, 11, 0), 24);
        db.update("UPDATE send_order SET order_status=3,cancel_reason=1 WHERE order_id='T2'");
        order("M0", "u2", LocalDateTime.of(2026, 5, 30, 12, 0), 24);
        db.update("UPDATE send_order SET order_status=3,cancel_reason=0 WHERE order_id='M0'");

        var filtered = request(get(ROOT + "cancellations?orderDate=2026-05-31&cancelReason=0&page=1&pageSize=1"),
                staff, 200);
        assertThat(filtered.path("total").asInt()).isOne();
        assertThat(filtered.path("page").asInt()).isOne();
        assertThat(filtered.path("pageSize").asInt()).isOne();
        assertThat(filtered.path("items")).hasSize(1);
        assertThat(filtered.at("/items/0/orderId").asText()).isEqualTo("M1");
        assertThat(filtered.at("/items/0/orderStatus").asInt()).isEqualTo(3);
        assertThat(filtered.at("/items/0/cancelReason").asInt()).isZero();

        var stats = request(get(ROOT + "cancellation-stats?orderDate=2026-05-31"), staff, 200);
        assertThat(stats.path("total").asInt()).isEqualTo(3);
        assertThat(stats.path("manual").asInt()).isOne();
        assertThat(stats.path("timeout").asInt()).isEqualTo(2);
        assertThat(stats.path("timeoutRate").asDouble()).isCloseTo(2.0 / 3.0, within(1e-9));

        var pageOne = request(get(ROOT + "cancellations?orderDate=2026-05-31&page=1&pageSize=2"), staff, 200);
        assertThat(pageOne.path("total").asInt()).isEqualTo(3);
        assertThat(pageOne.path("items")).hasSize(2);
        assertThat(pageOne.at("/items/0/orderId").asText()).isEqualTo("T2");
        assertThat(pageOne.at("/items/1/orderId").asText()).isEqualTo("T1");
        var pageTwo = request(get(ROOT + "cancellations?orderDate=2026-05-31&page=2&pageSize=2"), staff, 200);
        assertThat(pageTwo.path("total").asInt()).isEqualTo(3);
        assertThat(pageTwo.path("items")).hasSize(1);
        assertThat(pageTwo.at("/items/0/orderId").asText()).isEqualTo("M1");
        var timeoutOnly = request(get(ROOT + "cancellations?orderDate=2026-05-31&cancelReason=1"), staff, 200);
        assertThat(timeoutOnly.path("total").asInt()).isEqualTo(2);
        var allCancelled = request(get(ROOT + "cancellations?page=1&pageSize=20"), staff, 200);
        assertThat(allCancelled.path("total").asInt()).isEqualTo(4);

        var overdue = request(get(ROOT + "overdue?page=1&pageSize=20"), staff, 200);
        assertThat(overdue.path("total").asInt()).isOne();
        assertThat(overdue.path("items")).hasSize(1);
        assertThat(overdue.at("/items/0/orderId").asText()).isEqualTo("A1");
        assertThat(status("A1")).isZero();
        assertThat(arrival("A1")).isNull();

        var mine = request(get(ROOT + "cancellations?orderDate=2026-05-31"), owner, 200);
        assertThat(mine.path("total").asInt()).isOne();
        assertThat(mine.path("items")).hasSize(1);
        assertThat(mine.at("/items/0/orderId").asText()).isEqualTo("M1");
        var mineDetail = request(get(ROOT + "M1"), owner, 200);
        assertThat(mineDetail.path("orderStatus").asInt()).isEqualTo(3);
        assertThat(mineDetail.path("cancelReason").asInt()).isZero();
        request(get(ROOT + "T1"), owner, 404);

        var deniedOverdue = request(get(ROOT + "overdue"), owner, 403);
        assertThat(deniedOverdue.path("code").asText()).isEqualTo("CANCEL_LEDGER_FORBIDDEN");
        assertThat(deniedOverdue.path("message").asText()).isEqualTo("当前账户无权查看本站取消记录！");
        var deniedStats = request(get(ROOT + "cancellation-stats?orderDate=2026-05-31"), owner, 403);
        assertThat(deniedStats.path("code").asText()).isEqualTo("CANCEL_LEDGER_FORBIDDEN");

        assertThat(request(get(ROOT + "cancellations?pageSize=101"), staff, 400).path("code").asText())
                .isEqualTo("INVALID_QUERY");
        assertThat(request(get(ROOT + "cancellations?cancelReason=2"), staff, 400).path("code").asText())
                .isEqualTo("INVALID_QUERY");
        assertThat(request(get(ROOT + "overdue?page=0"), staff, 400).path("code").asText())
                .isEqualTo("INVALID_QUERY");
        assertThat(request(get(ROOT + "cancellation-stats"), staff, 400).path("code").asText())
                .isEqualTo("INVALID_QUERY");
    }
}
