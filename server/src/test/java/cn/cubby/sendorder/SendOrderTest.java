package cn.cubby.sendorder;

import cn.cubby.AcceptanceTest;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class SendOrderTest extends AcceptanceTest {
    @MockitoBean
    SendCodeGenerator codes;

    @BeforeEach
    void resetTariffsAndCodes() {
        db.execute("TRUNCATE tariff_standard CASCADE");
        var seq = new AtomicInteger(10000000);
        when(codes.next()).thenAnswer(invocation -> "JS" + seq.getAndIncrement());
    }

    private int seedTariff(String carrier, String applyCondition, String billingRule, boolean enabled) {
        return db.queryForObject("""
                INSERT INTO tariff_standard(carrier_name,apply_condition,billing_rule,is_enabled)
                VALUES (?,?,?,?) RETURNING tariff_id
                """, Integer.class, carrier, applyCondition, billingRule, enabled);
    }

    private Map<String, Object> quoteBody(String carrier, String item, String region, Object weight) {
        var map = new LinkedHashMap<String, Object>();
        map.put("carrierName", carrier);
        map.put("itemType", item);
        map.put("region", region);
        map.put("estimatedWeight", weight);
        return map;
    }

    private Map<String, Object> orderBody() {
        var map = new LinkedHashMap<String, Object>();
        map.put("carrierName", "EMS");
        map.put("itemType", "文件");
        map.put("region", "浙江省");
        map.put("estimatedWeight", "1");
        map.put("senderName", "甲");
        map.put("senderMobile", "13800000000");
        map.put("receiverName", "乙");
        map.put("receiverMobile", "13900000000");
        map.put("detailAddress", "杭州市西湖区文三路 478 号");
        return map;
    }

    private String userId(String mobile) {
        return db.queryForObject("SELECT user_id FROM user_account WHERE mobile=?", String.class, mobile);
    }

    private int orderCount() {
        return db.queryForObject("SELECT count(*) FROM send_order", Integer.class);
    }

    @Test
    @DisplayName("TC-D01-01 首续重和固定价试算")
    void quoteStepAndFixed() throws Exception {
        String user = register("13800000000");
        int zto = seedTariff("中通快递", "{\"region\":\"浙江省\",\"itemType\":\"文件\"}",
                "{\"mode\":\"STEP\",\"firstKg\":\"1.000\",\"firstPrice\":\"8.00\",\"stepKg\":\"1.000\",\"stepPrice\":\"2.00\"}", true);
        int ems = seedTariff("EMS", "{\"region\":\"浙江省\",\"itemType\":\"文件\"}",
                "{\"mode\":\"FIXED\",\"price\":\"15.00\"}", true);

        var noWeight = submit("send-orders/quote", quoteBody("中通快递", "文件", "浙江省", null), user, 200);
        assertThat(noWeight.path("tariffId").asInt()).isEqualTo(zto);
        assertThat(noWeight.path("estimatedFee").asText()).isEqualTo("8.00");
        var firstKg = submit("send-orders/quote", quoteBody("中通快递", "文件", "浙江省", "1"), user, 200);
        assertThat(firstKg.path("estimatedFee").asText()).isEqualTo("8.00");
        var oneGram = submit("send-orders/quote", quoteBody("中通快递", "文件", "浙江省", "1.001"), user, 200);
        assertThat(oneGram.path("estimatedFee").asText()).isEqualTo("10.00");
        var twoThirtyFive = submit("send-orders/quote", quoteBody("中通快递", "文件", "浙江省", "2.35"), user, 200);
        assertThat(twoThirtyFive.path("estimatedFee").asText()).isEqualTo("12.00");

        var switcher = submit("send-orders/quote", quoteBody("EMS", "文件", "浙江省", "2.35"), user, 200);
        assertThat(switcher.path("tariffId").asInt()).isEqualTo(ems);
        assertThat(switcher.path("estimatedFee").asText()).isEqualTo("15.00");

        var missingRegion = submit("send-orders/quote", quoteBody("中通快递", "文件", "", "2.35"), user, 400);
        assertThat(missingRegion.path("code").asText()).isEqualTo("INVALID_REGION");
        assertThat(missingRegion.path("message").asText()).isEqualTo("请先选择收件地区！");
        for (String weight : List.of("0", "1.0001")) {
            var bad = submit("send-orders/quote", quoteBody("中通快递", "文件", "浙江省", weight), user, 400);
            assertThat(bad.path("code").asText()).isEqualTo("INVALID_WEIGHT");
            assertThat(bad.path("message").asText()).isEqualTo("请填写大于零且最多三位小数的重量！");
        }
        assertThat(orderCount()).isZero();
    }

    @Test
    @DisplayName("TC-D01-02 无唯一报价时下单")
    void noUniqueQuoteStillOrders() throws Exception {
        String user = register("13800000000");
        seedTariff("顺丰速运", "{\"region\":\"浙江省\",\"itemType\":\"衣物\"}", "{\"mode\":\"FIXED\",\"price\":\"8.00\"}", false);
        seedTariff("EMS", "{\"region\":\"浙江省\",\"itemType\":\"衣物\"}", "{\"mode\":\"FIXED\",\"price\":\"8.00\"}", true);
        seedTariff("EMS", "{\"region\":\"浙江省\",\"itemType\":\"衣物\"}", "{\"mode\":\"FIXED\",\"price\":\"9.00\"}", true);
        seedTariff("圆通速递", "{\"region\":\"浙江省\",\"itemType\":\"衣物\"}", "无法解析的计费文本", true);

        List<String> created = new ArrayList<>();
        for (String carrier : List.of("顺丰速运", "EMS", "圆通速递")) {
            var quote = submit("send-orders/quote", quoteBody(carrier, "衣物", "浙江省", null), user, 200);
            assertThat(quote.path("tariffId").isNull()).isTrue();
            assertThat(quote.path("estimatedFee").isNull()).isTrue();

            var body = orderBody();
            body.put("carrierName", carrier);
            body.put("itemType", "衣物");
            var order = submit("send-orders", body, user, 201);
            assertThat(order.path("orderStatus").asInt()).isZero();
            assertThat(order.path("tariffId").isNull()).isTrue();
            assertThat(order.path("estimatedFee").isNull()).isTrue();
            created.add(order.path("orderId").asText());
        }
        assertThat(orderCount()).isEqualTo(3);

        int sf = seedTariff("顺丰速运", "{\"region\":\"浙江省\",\"itemType\":\"衣物\"}", "{\"mode\":\"FIXED\",\"price\":\"0.01\"}", true);
        var updatedQuote = submit("send-orders/quote", quoteBody("顺丰速运", "衣物", "浙江省", null), user, 200);
        assertThat(updatedQuote.path("tariffId").asInt()).isEqualTo(sf);
        assertThat(updatedQuote.path("estimatedFee").asText()).isEqualTo("0.01");
        var body = orderBody();
        body.put("carrierName", "顺丰速运");
        body.put("itemType", "衣物");
        var priced = submit("send-orders", body, user, 201);
        assertThat(priced.path("tariffId").asInt()).isEqualTo(sf);
        assertThat(priced.path("estimatedFee").asText()).isEqualTo("0.01");
        for (String id : created) {
            var old = db.queryForMap("SELECT tariff_id,estimated_fee FROM send_order WHERE order_id=?", id);
            assertThat(old.get("tariff_id")).isNull();
            assertThat(old.get("estimated_fee")).isNull();
        }
    }

    @Test
    @DisplayName("TC-D02-01 校验物品类型及寄收资料")
    void createValidation() throws Exception {
        String user = register("13800000000");

        var missingItem = orderBody();
        missingItem.remove("itemType");
        var missing = submit("send-orders", missingItem, user, 400);
        assertThat(missing.path("code").asText()).isEqualTo("INCOMPLETE_RECEIVER");
        assertThat(missing.path("message").asText()).isEqualTo("请完整填写收件人信息及物品类型！");
        var emptyItem = orderBody();
        emptyItem.put("itemType", "");
        var empty = submit("send-orders", emptyItem, user, 400);
        assertThat(empty.path("code").asText()).isEqualTo("INCOMPLETE_RECEIVER");

        var emptyAddress = orderBody();
        emptyAddress.put("detailAddress", "");
        var address = submit("send-orders", emptyAddress, user, 400);
        assertThat(address.path("code").asText()).isEqualTo("INVALID_ADDRESS");
        assertThat(address.path("message").asText()).isEqualTo("收件地址格式不正确，请检查后提交！");
        var longName = orderBody();
        longName.put("senderName", "名".repeat(51));
        var contact = submit("send-orders", longName, user, 400);
        assertThat(contact.path("code").asText()).isEqualTo("INVALID_CONTACT");
        assertThat(contact.path("message").asText()).isEqualTo("请核对寄件资料和双方姓名长度！");

        var shortMobile = orderBody();
        shortMobile.put("senderMobile", "13800");
        var mobile = submit("send-orders", shortMobile, user, 400);
        assertThat(mobile.path("code").asText()).isEqualTo("INVALID_MOBILE");
        assertThat(mobile.path("message").asText()).isEqualTo("请输入 11 位数字的手机号！");
        var badPrefix = orderBody();
        badPrefix.put("receiverMobile", "12800000000");
        var prefix = submit("send-orders", badPrefix, user, 400);
        assertThat(prefix.path("code").asText()).isEqualTo("INVALID_PREFIX");
        assertThat(prefix.path("message").asText()).isEqualTo("手机号段有误，请核对号码！");

        var badCarrier = orderBody();
        badCarrier.put("carrierName", "中通");
        var carrier = submit("send-orders", badCarrier, user, 400);
        assertThat(carrier.path("code").asText()).isEqualTo("INVALID_SELECTION");
        assertThat(carrier.path("message").asText()).isEqualTo("请从列表选择物品类型和快递公司！");

        assertThat(orderCount()).isZero();
        verify(codes, never()).next();
    }

    @Test
    @DisplayName("TC-D02-02 下单快照和跨日截止时间")
    void snapshotAndDeadline() throws Exception {
        long offset = Duration.between(start, Instant.parse("2026-12-17T15:00:00Z")).getSeconds();
        advance((int) offset);
        String user = register("13800000000");
        String uid = userId("13800000000");
        assertThat(db.queryForObject("SELECT user_name FROM user_account WHERE user_id=?", String.class, uid)).isNull();
        int ems = seedTariff("EMS", "{\"region\":\"江苏省\",\"itemType\":\"文件\"}", "{\"mode\":\"FIXED\",\"price\":\"8.00\"}", true);

        var body = orderBody();
        body.put("senderName", "林晓");
        body.put("senderMobile", " +8613800000000 ");
        body.put("receiverName", "乙");
        body.put("receiverMobile", " +8613900000000 ");
        body.put("region", "江苏省");
        body.put("detailAddress", "南京市鼓楼区汉口路 22 号");
        long begin = System.nanoTime();
        var created = submit("send-orders", body, user, 201);
        long elapsed = (System.nanoTime() - begin) / 1_000_000;
        assertThat(elapsed).isLessThan(3000);

        String orderId = created.path("orderId").asText();
        String sendCode = created.path("sendCode").asText();
        assertThat(orderId).isNotBlank();
        assertThat(sendCode).matches("JS[0-9]{8}");
        assertThat(created.path("orderStatus").asInt()).isZero();
        assertThat(created.path("senderName").asText()).isEqualTo("林晓");
        assertThat(created.path("senderMobile").asText()).isEqualTo("13800000000");
        assertThat(created.path("receiverMobile").asText()).isEqualTo("13900000000");
        assertThat(created.path("receiverAddress").asText()).isEqualTo("江苏省南京市鼓楼区汉口路 22 号");
        assertThat(OffsetDateTime.parse(created.path("orderTime").asText()))
                .isEqualTo(OffsetDateTime.parse("2026-12-17T23:00:00+08:00"));
        assertThat(created.path("arrivalLimitHours").asInt()).isEqualTo(24);
        assertThat(OffsetDateTime.parse(created.path("arrivalDeadline").asText()))
                .isEqualTo(OffsetDateTime.parse("2026-12-18T23:00:00+08:00"));
        assertThat(created.path("tariffId").asInt()).isEqualTo(ems);
        assertThat(created.path("estimatedFee").asText()).isEqualTo("8.00");
        assertThat(db.queryForObject("SELECT sender_id FROM send_order WHERE order_id=?", String.class, orderId))
                .isEqualTo(uid);
        assertThat(db.queryForObject("SELECT send_code FROM send_order WHERE order_id=?", String.class, orderId))
                .isEqualTo(sendCode);

        db.update("UPDATE user_account SET mobile='13700000000' WHERE user_id=?", uid);
        db.update("UPDATE tariff_standard SET billing_rule=? WHERE tariff_id=?", "{\"mode\":\"FIXED\",\"price\":\"12.00\"}", ems);
        var detail = request(get("/api/send-orders/" + orderId), user, 200);
        assertThat(detail.path("senderMobile").asText()).isEqualTo("13800000000");
        assertThat(detail.path("tariffId").asInt()).isEqualTo(ems);
        assertThat(detail.path("estimatedFee").asText()).isEqualTo("8.00");
        assertThat(OffsetDateTime.parse(detail.path("arrivalDeadline").asText()))
                .isEqualTo(OffsetDateTime.parse("2026-12-18T23:00:00+08:00"));
        assertThat(detail.path("arrivalLimitHours").asInt()).isEqualTo(24);
    }

    @Test
    @DisplayName("TC-D02-03 寄件码冲突重试")
    void sendCodeRetry() throws Exception {
        String user = register("13800000000");
        db.update("INSERT INTO user_account(user_id,mobile) VALUES ('u2','13800000002')");
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,item_type,sender_name,sender_mobile,
                    receiver_name,receiver_mobile,receiver_address,send_code,order_status,order_time,
                    arrival_limit_hours,arrival_deadline,cancel_reason)
                VALUES ('OLD','u2','EMS','文件','乙','13800000002','丙','13900000003',
                    '浙江省杭州市西湖区文三路 1 号','JS00000001',3,'2026-06-01 10:00',24,'2026-06-02 10:00',0)
                """);
        when(codes.next()).thenReturn("JS00000001", "JS00000002");
        var created = submit("send-orders", orderBody(), user, 201);
        assertThat(created.path("sendCode").asText()).isEqualTo("JS00000002");
        assertThat(orderCount()).isEqualTo(2);
        assertThat(db.queryForObject("SELECT send_code FROM send_order WHERE order_id='OLD'", String.class))
                .isEqualTo("JS00000001");

        clearInvocations(codes);
        when(codes.next()).thenReturn("JS00000001");
        var failed = submit("send-orders", orderBody(), user, 500);
        assertThat(failed.path("code").asText()).isEqualTo("ORDER_CREATE_FAILED");
        assertThat(failed.path("message").asText()).isEqualTo("下单失败，请重试！");
        verify(codes, times(3)).next();
        assertThat(orderCount()).isEqualTo(2);
        assertThat(db.queryForObject("SELECT count(*) FROM send_order WHERE send_code='JS00000001'", Integer.class)).isOne();
    }

    @Test
    @DisplayName("TC-D02-04 本人分页和全站下单统计")
    void pagingAndStatistics() throws Exception {
        String user = register("13800000000");
        String other = register("13800000002");
        String u1 = userId("13800000000");
        String u2 = userId("13800000002");
        int fileTariff = seedTariff("EMS", "{\"region\":\"浙江省\",\"itemType\":\"文件\"}", "{\"mode\":\"FIXED\",\"price\":\"8.00\"}", true);
        int clothTariff = seedTariff("EMS", "{\"region\":\"浙江省\",\"itemType\":\"衣物\"}", "{\"mode\":\"FIXED\",\"price\":\"12.00\"}", true);
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,tariff_id,item_type,sender_name,sender_mobile,
                    receiver_name,receiver_mobile,receiver_address,estimated_fee,send_code,order_status,order_time,
                    arrival_limit_hours,arrival_deadline)
                VALUES ('A',?,'EMS',?,'文件','甲','13800000000','乙','13900000003','浙江省杭州市西湖区1号',
                    8.00,'JSA',0,'2026-06-01 09:00',24,'2026-06-02 09:00')
                """, u1, fileTariff);
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,item_type,sender_name,sender_mobile,
                    receiver_name,receiver_mobile,receiver_address,send_code,order_status,order_time,
                    arrival_limit_hours,arrival_deadline)
                VALUES ('B',?,'EMS','文件','甲','13800000000','乙','13900000003','浙江省杭州市西湖区1号',
                    'JSB',0,'2026-06-01 09:30',24,'2026-06-02 09:30')
                """, u1);
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,tariff_id,item_type,sender_name,sender_mobile,
                    receiver_name,receiver_mobile,receiver_address,estimated_fee,send_code,order_status,order_time,
                    arrival_limit_hours,arrival_deadline,cancel_reason)
                VALUES ('C',?,'EMS',?,'衣物','乙','13800000002','丙','13900000004','浙江省杭州市西湖区2号',
                    12.00,'JSC',3,'2026-06-01 09:10',24,'2026-06-02 09:10',0)
                """, u2, clothTariff);
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,item_type,sender_name,sender_mobile,
                    receiver_name,receiver_mobile,receiver_address,send_code,order_status,order_time,
                    arrival_limit_hours,arrival_deadline,arrival_time,identity_result,inspection_result,
                    actual_weight,actual_fee,pay_time)
                VALUES ('D',?,'EMS','日用品','乙','13800000002','丙','13900000004','浙江省杭州市西湖区2号',
                    'JSD',1,'2026-05-31 10:00',24,'2026-06-01 10:00','2026-05-31 11:00',1,1,1.000,10.00,'2026-05-31 12:00')
                """, u2);

        long begin = System.nanoTime();
        var first = request(get("/api/send-orders").param("status", "0").param("page", "1").param("pageSize", "1"), user, 200);
        assertThat((System.nanoTime() - begin) / 1_000_000).isLessThan(3000);
        assertThat(first.path("total").asInt()).isEqualTo(2);
        assertThat(first.path("page").asInt()).isOne();
        assertThat(first.path("pageSize").asInt()).isOne();
        assertThat(first.path("items")).hasSize(1);
        assertThat(first.path("items").get(0).path("orderId").asText()).isEqualTo("B");
        assertThat(first.path("items").get(0).path("estimatedFee").isNull()).isTrue();
        var second = request(get("/api/send-orders").param("status", "0").param("page", "2").param("pageSize", "1"), user, 200);
        assertThat(second.path("items")).hasSize(1);
        assertThat(second.path("items").get(0).path("orderId").asText()).isEqualTo("A");
        assertThat(second.path("items").get(0).path("estimatedFee").asText()).isEqualTo("8.00");

        var forbiddenOrder = request(get("/api/send-orders/C"), user, 404);
        assertThat(forbiddenOrder.path("code").asText()).isEqualTo("ORDER_INACCESSIBLE");
        assertThat(forbiddenOrder.path("message").asText()).isEqualTo("无法访问该订单！");

        String staff = operator();
        var today = request(get("/api/send-orders/statistics").param("orderDate", "2026-06-01"), staff, 200);
        assertThat(today.path("orderCount").asInt()).isEqualTo(3);
        assertThat(today.path("estimatedTotal").asText()).isEqualTo("20.00");
        assertThat(today.path("missingCount").asInt()).isOne();
        Map<String, Integer> byItem = new HashMap<>();
        int sum = 0;
        for (JsonNode row : today.path("byItem")) {
            byItem.put(row.path("itemType").asText(), row.path("count").asInt());
            sum += row.path("count").asInt();
        }
        assertThat(byItem).containsEntry("文件", 2).containsEntry("衣物", 1);
        assertThat(sum).isEqualTo(3);

        var emptyDay = request(get("/api/send-orders/statistics").param("orderDate", "2026-06-02"), staff, 200);
        assertThat(emptyDay.path("orderCount").asInt()).isZero();
        assertThat(emptyDay.path("estimatedTotal").isNull()).isTrue();
        assertThat(emptyDay.path("missingCount").asInt()).isZero();
        assertThat(emptyDay.path("byItem")).isEmpty();

        var tooLarge = request(get("/api/send-orders").param("pageSize", "101"), user, 400);
        assertThat(tooLarge.path("code").asText()).isEqualTo("INVALID_QUERY");
        assertThat(tooLarge.path("message").asText()).isEqualTo("请核对筛选条件和分页参数！");
        var statsForbidden = request(get("/api/send-orders/statistics").param("orderDate", "2026-06-01"), user, 403);
        assertThat(statsForbidden.path("code").asText()).isEqualTo("SEND_STATS_FORBIDDEN");
        assertThat(statsForbidden.path("message").asText()).isEqualTo("当前账户无权查看本站寄件统计！");
        var listForbidden = request(get("/api/send-orders"), staff, 403);
        assertThat(listForbidden.path("code").asText()).isEqualTo("SEND_FORBIDDEN");
        assertThat(listForbidden.path("message").asText()).isEqualTo("当前账户无权办理寄件业务！");
        assertThat(other).isNotBlank();
    }

    @Test
    @DisplayName("TC-D03-01 地址联想与草稿隔离（服务端历史地址）")
    void addressSuggestions() throws Exception {
        String user = register("13800000000");
        String otherUser = register("13800000002");
        String u1 = userId("13800000000");
        String u2 = userId("13800000002");
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,item_type,sender_name,sender_mobile,
                    receiver_name,receiver_mobile,receiver_address,send_code,order_status,order_time,
                    arrival_limit_hours,arrival_deadline,cancel_reason)
                VALUES ('O1',?,'EMS','文件','甲','13800000000','丙','13900000003',
                    '浙江省杭州市西湖区文三路 478 号','JSO1',3,'2026-06-01 08:00',24,'2026-06-02 08:00',0)
                """, u1);
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,item_type,sender_name,sender_mobile,
                    receiver_name,receiver_mobile,receiver_address,send_code,order_status,order_time,
                    arrival_limit_hours,arrival_deadline,arrival_time,inspection_result)
                VALUES ('O2',?,'EMS','文件','甲','13800000000','丙','13900000003',
                    '浙江省杭州市西湖区文三路 478 号','JSO2',4,'2026-05-31 08:00',24,'2026-06-01 08:00','2026-05-31 09:00',0)
                """, u1);
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,item_type,sender_name,sender_mobile,
                    receiver_name,receiver_mobile,receiver_address,send_code,order_status,order_time,
                    arrival_limit_hours,arrival_deadline,arrival_time,inspection_result)
                VALUES ('O3',?,'EMS','文件','甲','13800000000','丁','13900000004',
                    '浙江省杭州市西湖区文二路 8 号','JSO3',4,'2026-05-30 08:00',24,'2026-05-31 08:00','2026-05-30 09:00',0)
                """, u1);
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,item_type,sender_name,sender_mobile,
                    receiver_name,receiver_mobile,receiver_address,send_code,order_status,order_time,
                    arrival_limit_hours,arrival_deadline)
                VALUES ('O4',?,'EMS','文件','乙','13800000002','戊','13900000005',
                    '浙江省杭州市西湖区文三路 478 号','JSO4',0,'2026-06-01 09:00',24,'2026-06-02 09:00')
                """, u2);

        var wensan = request(get("/api/send-orders/addresses").param("keyword", "文三路"), user, 200);
        assertThat(wensan).hasSize(1);
        assertThat(wensan.get(0).path("receiverName").asText()).isEqualTo("丙");
        assertThat(wensan.get(0).path("receiverMobile").asText()).isEqualTo("13900000003");
        assertThat(wensan.get(0).path("receiverAddress").asText()).isEqualTo("浙江省杭州市西湖区文三路 478 号");

        var wener = request(get("/api/send-orders/addresses").param("keyword", "文二路"), user, 200);
        assertThat(wener).hasSize(1);
        assertThat(wener.get(0).path("receiverName").asText()).isEqualTo("丁");
        assertThat(wener.get(0).path("receiverAddress").asText()).isEqualTo("浙江省杭州市西湖区文二路 8 号");

        var all = request(get("/api/send-orders/addresses"), user, 200);
        assertThat(all).hasSize(2);
        assertThat(all.get(0).path("receiverAddress").asText()).contains("文三路");
        assertThat(all.get(1).path("receiverAddress").asText()).contains("文二路");
        assertThat(db.queryForObject("SELECT count(*) FROM send_order WHERE sender_id=?", Integer.class, u1)).isEqualTo(3);

        var otherAddresses = request(get("/api/send-orders/addresses"), otherUser, 200);
        assertThat(otherAddresses).hasSize(1);
        assertThat(otherAddresses.get(0).path("receiverName").asText()).isEqualTo("戊");
    }

    @Test
    @DisplayName("D01 补充：地区全部被拒、小数续重进位、零续价、超上限与损坏条件")
    void quoteAdditionalRules() throws Exception {
        String user = register("13800000000");
        var regionAll = submit("send-orders/quote", quoteBody("中通快递", "文件", "全部", null), user, 400);
        assertThat(regionAll.path("code").asText()).isEqualTo("INVALID_REGION");
        assertThat(regionAll.path("message").asText()).isEqualTo("请先选择收件地区！");

        seedTariff("圆通速递", "{\"region\":\"浙江省\",\"itemType\":\"文件\"}",
                "{\"mode\":\"STEP\",\"firstKg\":\"1.000\",\"firstPrice\":\"8.00\",\"stepKg\":\"0.3\",\"stepPrice\":\"1.00\"}", true);
        var carry = submit("send-orders/quote", quoteBody("圆通速递", "文件", "浙江省", "1.31"), user, 200);
        assertThat(carry.path("estimatedFee").asText()).isEqualTo("10.00");
        var exact = submit("send-orders/quote", quoteBody("圆通速递", "文件", "浙江省", "1.3"), user, 200);
        assertThat(exact.path("estimatedFee").asText()).isEqualTo("9.00");
        var first = submit("send-orders/quote", quoteBody("圆通速递", "文件", "浙江省", "1.0"), user, 200);
        assertThat(first.path("estimatedFee").asText()).isEqualTo("8.00");

        seedTariff("韵达快递", "{\"region\":\"浙江省\",\"itemType\":\"衣物\"}",
                "{\"mode\":\"STEP\",\"firstKg\":\"1.000\",\"firstPrice\":\"8.00\",\"stepKg\":\"1.000\",\"stepPrice\":\"0.00\"}", true);
        var zeroStepPrice = submit("send-orders/quote", quoteBody("韵达快递", "衣物", "浙江省", "2.35"), user, 200);
        assertThat(zeroStepPrice.path("estimatedFee").asText()).isEqualTo("8.00");

        seedTariff("申通快递", "{\"region\":\"浙江省\",\"itemType\":\"食品\"}",
                "{\"mode\":\"STEP\",\"firstKg\":\"1.000\",\"firstPrice\":\"99999999.00\",\"stepKg\":\"1.000\",\"stepPrice\":\"99999999.99\"}", true);
        var overflow = submit("send-orders/quote", quoteBody("申通快递", "食品", "浙江省", "2"), user, 200);
        assertThat(overflow.path("estimatedFee").isNull()).isTrue();
        assertThat(overflow.path("tariffId").isNull()).isTrue();

        seedTariff("极兔速递", "{\"region\":\"浙江省\",\"itemType\":\"文件\"} trailing",
                "{\"mode\":\"FIXED\",\"price\":\"8.00\"}", true);
        seedTariff("顺丰速运", "{\"region\":\"浙江省\",\"region\":\"江苏省\",\"itemType\":\"文件\"}",
                "{\"mode\":\"FIXED\",\"price\":\"8.00\"}", true);
        for (String carrier : List.of("极兔速递", "顺丰速运")) {
            var broken = submit("send-orders/quote", quoteBody(carrier, "文件", "浙江省", null), user, 200);
            assertThat(broken.path("estimatedFee").isNull()).isTrue();
            assertThat(broken.path("tariffId").isNull()).isTrue();
        }
    }

    @Test
    @DisplayName("D02 补充：缺项/长度/地址边界、手机号 +86 空格与三端权限")
    void createBoundariesAndAuth() throws Exception {
        String user = register("13800000000");
        String staff = operator();
        String device = submit("device-sessions", Map.of("deviceId", "KIOSK-01", "credential", "device-test"),
                null, 200).get("accessToken").asText();

        var noReceiver = orderBody();
        noReceiver.remove("receiverName");
        assertThat(submit("send-orders", noReceiver, user, 400).path("code").asText()).isEqualTo("INCOMPLETE_RECEIVER");
        var noReceiverMobile = orderBody();
        noReceiverMobile.remove("receiverMobile");
        assertThat(submit("send-orders", noReceiverMobile, user, 400).path("code").asText()).isEqualTo("INCOMPLETE_RECEIVER");
        var noSender = orderBody();
        noSender.remove("senderName");
        assertThat(submit("send-orders", noSender, user, 400).path("code").asText()).isEqualTo("INVALID_CONTACT");
        var noSenderMobile = orderBody();
        noSenderMobile.remove("senderMobile");
        assertThat(submit("send-orders", noSenderMobile, user, 400).path("code").asText()).isEqualTo("INVALID_CONTACT");
        var longReceiver = orderBody();
        longReceiver.put("receiverName", "名".repeat(51));
        var receiverContact = submit("send-orders", longReceiver, user, 400);
        assertThat(receiverContact.path("code").asText()).isEqualTo("INVALID_CONTACT");
        assertThat(receiverContact.path("message").asText()).isEqualTo("请核对寄件资料和双方姓名长度！");

        var overLength = orderBody();
        overLength.put("detailAddress", "路".repeat(298));
        assertThat(submit("send-orders", overLength, user, 400).path("code").asText()).isEqualTo("INVALID_ADDRESS");
        var plus86Space = orderBody();
        plus86Space.put("senderMobile", "+86 13800000000");
        var mobileError = submit("send-orders", plus86Space, user, 400);
        assertThat(mobileError.path("code").asText()).isEqualTo("INVALID_MOBILE");
        assertThat(orderCount()).isZero();

        var exactLength = orderBody();
        exactLength.put("detailAddress", "路".repeat(297));
        var created = submit("send-orders", exactLength, user, 201);
        assertThat(created.path("receiverAddress").asText().codePointCount(0,
                created.path("receiverAddress").asText().length())).isEqualTo(300);
        assertThat(orderCount()).isOne();

        assertThat(submit("send-orders", orderBody(), null, 401).path("code").asText()).isEqualTo("UNAUTHORIZED");
        assertThat(submit("send-orders/quote", quoteBody("EMS", "文件", "浙江省", null), null, 401)
                .path("code").asText()).isEqualTo("UNAUTHORIZED");
        var operatorCreate = submit("send-orders", orderBody(), staff, 403);
        assertThat(operatorCreate.path("code").asText()).isEqualTo("SEND_FORBIDDEN");
        assertThat(operatorCreate.path("message").asText()).isEqualTo("当前账户无权办理寄件业务！");
        var deviceCreate = submit("send-orders", orderBody(), device, 403);
        assertThat(deviceCreate.path("code").asText()).isEqualTo("SEND_FORBIDDEN");
        var deviceQuote = submit("send-orders/quote", quoteBody("EMS", "文件", "浙江省", null), device, 403);
        assertThat(deviceQuote.path("code").asText()).isEqualTo("SEND_FORBIDDEN");
    }

    @Test
    @DisplayName("D 补充：分页极端参数与上海自然日统计边界")
    void pagingEdgesAndDayBoundaries() throws Exception {
        String user = register("13800000000");
        String uid = userId("13800000000");
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,item_type,sender_name,sender_mobile,
                    receiver_name,receiver_mobile,receiver_address,send_code,order_status,order_time,
                    arrival_limit_hours,arrival_deadline)
                VALUES ('O1',?,'EMS','文件','甲','13800000000','乙','13900000003','浙江省杭州市西湖区1号',
                    'B1',0,'2026-06-01 23:59:59',24,'2026-06-02 23:59:59')
                """, uid);
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,item_type,sender_name,sender_mobile,
                    receiver_name,receiver_mobile,receiver_address,send_code,order_status,order_time,
                    arrival_limit_hours,arrival_deadline)
                VALUES ('O2',?,'EMS','衣物','甲','13800000000','乙','13900000003','浙江省杭州市西湖区2号',
                    'B2',0,'2026-06-02 00:00:00',24,'2026-06-03 00:00:00')
                """, uid);
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,item_type,sender_name,sender_mobile,
                    receiver_name,receiver_mobile,receiver_address,send_code,order_status,order_time,
                    arrival_limit_hours,arrival_deadline)
                VALUES ('O3',?,'EMS','数码','甲','13800000000','乙','13900000003','浙江省杭州市西湖区3号',
                    'B3',0,'2026-05-31 23:59:59',24,'2026-06-01 23:59:59')
                """, uid);

        assertThat(request(get("/api/send-orders").param("page", "0"), user, 400).path("code").asText())
                .isEqualTo("INVALID_QUERY");
        assertThat(request(get("/api/send-orders").param("status", "5"), user, 400).path("code").asText())
                .isEqualTo("INVALID_QUERY");
        var hugePage = request(get("/api/send-orders").param("page", "2147483647").param("pageSize", "100"), user, 200);
        assertThat(hugePage.path("total").asInt()).isEqualTo(3);
        assertThat(hugePage.path("page").asInt()).isEqualTo(2147483647);
        assertThat(hugePage.path("items")).isEmpty();

        String staff = operator();
        var firstDay = request(get("/api/send-orders/statistics").param("orderDate", "2026-06-01"), staff, 200);
        assertThat(firstDay.path("orderCount").asInt()).isOne();
        assertThat(firstDay.path("estimatedTotal").isNull()).isTrue();
        assertThat(firstDay.path("missingCount").asInt()).isOne();
        assertThat(firstDay.path("byItem")).hasSize(1);
        assertThat(firstDay.path("byItem").get(0).path("itemType").asText()).isEqualTo("文件");
        assertThat(firstDay.path("byItem").get(0).path("count").asInt()).isOne();

        var secondDay = request(get("/api/send-orders/statistics").param("orderDate", "2026-06-02"), staff, 200);
        assertThat(secondDay.path("orderCount").asInt()).isOne();
        assertThat(secondDay.path("byItem").get(0).path("itemType").asText()).isEqualTo("衣物");
        var lastDay = request(get("/api/send-orders/statistics").param("orderDate", "2026-05-31"), staff, 200);
        assertThat(lastDay.path("orderCount").asInt()).isOne();
        assertThat(lastDay.path("byItem").get(0).path("itemType").asText()).isEqualTo("数码");
    }
}
