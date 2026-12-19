package cn.cubby.basedata;

import cn.cubby.AcceptanceTest;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class TariffTest extends AcceptanceTest {

    @BeforeEach
    void resetTariffs() {
        db.execute("TRUNCATE tariff_standard CASCADE");
    }

    private Map<String, Object> billing(String mode, Object... pairs) {
        var map = new LinkedHashMap<String, Object>();
        map.put("mode", mode);
        for (int i = 0; i + 1 < pairs.length; i += 2) map.put((String) pairs[i], pairs[i + 1]);
        return map;
    }

    private Map<String, Object> tariff(String carrier, String region, String item, Map<String, Object> rule) {
        var map = new LinkedHashMap<String, Object>();
        map.put("carrierName", carrier);
        map.put("region", region);
        map.put("itemType", item);
        map.put("billingRule", rule);
        return map;
    }

    private Map<String, Object> fixed(String carrier, String region, String item, String price) {
        return tariff(carrier, region, item, billing("FIXED", "price", price));
    }

    private int seedTariff(String carrier, String applyCondition, String billingRule, boolean enabled) {
        return db.queryForObject("""
                INSERT INTO tariff_standard(carrier_name,apply_condition,billing_rule,is_enabled)
                VALUES (?,?,?,?) RETURNING tariff_id
                """, Integer.class, carrier, applyCondition, billingRule, enabled);
    }

    private void order(String orderId, int tariffId, String fee) {
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,tariff_id,item_type,sender_name,sender_mobile,
                    receiver_name,receiver_mobile,receiver_address,estimated_fee,send_code,order_status,order_time,
                    arrival_limit_hours,arrival_deadline)
                VALUES (?, 'u1', 'EMS', ?, '文件', '甲', '13800000001', '乙', '13900000000',
                    '浙江省杭州市西湖区文三路 478 号', ?, ?, 0, '2026-06-01 10:00', 24, '2026-06-02 10:00')
                """, orderId, tariffId, new BigDecimal(fee), "JS" + orderId);
    }

    private int tariffCount() {
        return db.queryForObject("SELECT count(*) FROM tariff_standard", Integer.class);
    }

    private Map<String, Object> stored(int tariffId) {
        return db.queryForMap("SELECT carrier_name,apply_condition,billing_rule,is_enabled FROM tariff_standard WHERE tariff_id=?", tariffId);
    }

    @Test
    @DisplayName("TC-G02-01 资费校验与适用范围")
    void validationAndConflict() throws Exception {
        String staff = operator();
        String student = register("13800000005");
        request(get("/api/tariffs"), null, 401);
        var forbidden = request(get("/api/tariffs"), student, 403);
        assertThat(forbidden.path("code").asText()).isEqualTo("STAFF_ONLY");
        var regions = request(get("/api/tariff-regions"), student, 200);
        assertThat(regions.size()).isEqualTo(34);
        assertThat(regions.get(0).asText()).isEqualTo("北京市");

        var missingFirstPrice = submit("tariffs", tariff("EMS", "浙江省", "文件",
                billing("STEP", "firstKg", "1", "firstPrice", null, "stepKg", "1", "stepPrice", "2")), staff, 400);
        assertThat(missingFirstPrice.path("code").asText()).isEqualTo("INVALID_CONFIG");
        assertThat(missingFirstPrice.path("message").asText()).contains("首重价");

        var zeroStep = submit("tariffs", tariff("EMS", "浙江省", "文件",
                billing("STEP", "firstKg", "1", "firstPrice", "8", "stepKg", "0", "stepPrice", "2")), staff, 400);
        assertThat(zeroStep.path("code").asText()).isEqualTo("INVALID_CONFIG");
        assertThat(zeroStep.path("message").asText()).contains("续重单位");

        var threeDecimals = submit("tariffs", tariff("EMS", "浙江省", "文件",
                billing("STEP", "firstKg", "1", "firstPrice", "8", "stepKg", "1", "stepPrice", "2.001")), staff, 400);
        assertThat(threeDecimals.path("code").asText()).isEqualTo("INVALID_CONFIG");
        assertThat(threeDecimals.path("message").asText()).contains("续重价");

        var shortRegion = submit("tariffs", tariff("EMS", "江苏", "文件",
                billing("STEP", "firstKg", "1", "firstPrice", "8", "stepKg", "1", "stepPrice", "2")), staff, 400);
        assertThat(shortRegion.path("code").asText()).isEqualTo("INVALID_CONFIG");
        assertThat(shortRegion.path("message").asText()).contains("地区");
        assertThat(tariffCount()).isZero();

        long begin = System.nanoTime();
        var first = submit("tariffs", tariff("EMS", "浙江省", "文件",
                billing("STEP", "firstKg", "1", "firstPrice", "8", "stepKg", "1", "stepPrice", "2")), staff, 201);
        long elapsed = (System.nanoTime() - begin) / 1_000_000;
        assertThat(elapsed).isLessThan(2000);
        int t1 = first.path("tariffId").asInt();
        assertThat(first.path("enabled").asBoolean()).isTrue();
        assertThat(first.path("carrierName").asText()).isEqualTo("EMS");
        assertThat(first.path("region").asText()).isEqualTo("浙江省");
        assertThat(first.path("itemType").asText()).isEqualTo("文件");
        assertThat(first.path("billingRule").path("mode").asText()).isEqualTo("STEP");
        assertThat(first.path("billingRule").path("firstKg").asText()).isEqualTo("1.000");
        assertThat(first.path("billingRule").path("firstPrice").asText()).isEqualTo("8.00");
        assertThat(first.path("billingRule").path("stepKg").asText()).isEqualTo("1.000");
        assertThat(first.path("billingRule").path("stepPrice").asText()).isEqualTo("2.00");
        assertThat(stored(t1).get("apply_condition")).isEqualTo("{\"region\":\"浙江省\",\"itemType\":\"文件\"}");
        assertThat(stored(t1).get("billing_rule"))
                .isEqualTo("{\"mode\":\"STEP\",\"firstKg\":\"1.000\",\"firstPrice\":\"8.00\",\"stepKg\":\"1.000\",\"stepPrice\":\"2.00\"}");

        var conflict = submit("tariffs", fixed("EMS", "浙江省", "全部", "10"), staff, 409);
        assertThat(conflict.path("code").asText()).isEqualTo("TARIFF_CONFLICT");
        assertThat(conflict.path("message").asText()).isEqualTo("与已启用资费 " + t1 + " 的适用范围冲突！");
        assertThat(tariffCount()).isOne();

        var second = submit("tariffs", fixed("EMS", "浙江省", "衣物", "10"), staff, 201);
        int t2 = second.path("tariffId").asInt();
        assertThat(t2).isNotEqualTo(t1);
        assertThat(second.path("billingRule").path("mode").asText()).isEqualTo("FIXED");
        assertThat(second.path("billingRule").path("price").asText()).isEqualTo("10.00");

        var longRegion = submit("tariffs", tariff("EMS", "江苏省", "文件",
                billing("STEP", "firstKg", "1.001", "firstPrice", "2.01", "stepKg", "0.001", "stepPrice", "0.07")), staff, 201);
        int t3 = longRegion.path("tariffId").asInt();
        assertThat(stored(t3).get("apply_condition")).isEqualTo("{\"region\":\"江苏省\",\"itemType\":\"文件\"}");
        assertThat(stored(t3).get("billing_rule"))
                .isEqualTo("{\"mode\":\"STEP\",\"firstKg\":\"1.001\",\"firstPrice\":\"2.01\",\"stepKg\":\"0.001\",\"stepPrice\":\"0.07\"}");

        var all = request(get("/api/tariffs"), staff, 200);
        assertThat(all.path("total").asInt()).isEqualTo(3);
        assertThat(all.path("enabledCount").asInt()).isEqualTo(3);
        assertThat(all.path("items")).hasSize(3);
        assertThat(all.path("items").get(0).path("tariffId").asInt()).isEqualTo(t3);

        var enabledOnly = request(get("/api/tariffs").param("carrierName", "EMS").param("enabled", "true"), staff, 200);
        assertThat(enabledOnly.path("total").asInt()).isEqualTo(3);
        assertThat(enabledOnly.path("enabledCount").asInt()).isEqualTo(3);
        var none = request(get("/api/tariffs").param("enabled", "false"), staff, 200);
        assertThat(none.path("total").asInt()).isZero();
        var badCarrier = request(get("/api/tariffs").param("carrierName", "中通"), staff, 400);
        assertThat(badCarrier.path("code").asText()).isEqualTo("INVALID_CONFIG");
    }

    @Test
    @DisplayName("TC-G02-02 资费升版与历史查询")
    void versionsAndHistory() throws Exception {
        db.update("INSERT INTO user_account(user_id,mobile) VALUES ('u1','13800000001')");
        String staff = operator();
        int t1 = seedTariff("EMS", "{\"region\":\"浙江省\",\"itemType\":\"文件\"}", "{\"mode\":\"FIXED\",\"price\":\"8.00\"}", true);
        order("O1", t1, "8.00");
        db.update("UPDATE send_order SET arrival_time='2026-06-01 11:00' WHERE order_id='O1'");

        var replaced = submit("tariffs/" + t1, fixed("EMS", "浙江省", "文件", "10"), staff, 201);
        int t2 = replaced.path("tariffId").asInt();
        assertThat(t2).isNotEqualTo(t1);
        assertThat(replaced.path("enabled").asBoolean()).isTrue();
        assertThat(replaced.path("billingRule").path("price").asText()).isEqualTo("10.00");
        assertThat(stored(t1).get("is_enabled")).isEqualTo(false);
        assertThat(stored(t2).get("is_enabled")).isEqualTo(true);
        order("O2", t2, "10.00");
        assertThat(db.queryForMap("SELECT tariff_id,estimated_fee FROM send_order WHERE order_id='O1'"))
                .containsEntry("tariff_id", t1).containsEntry("estimated_fee", new BigDecimal("8.00"));

        var versions = request(get("/api/tariffs").param("carrierName", "EMS"), staff, 200);
        assertThat(versions.path("total").asInt()).isEqualTo(2);
        assertThat(versions.path("enabledCount").asInt()).isOne();
        assertThat(versions.path("items").get(0).path("tariffId").asInt()).isEqualTo(t2);
        assertThat(versions.path("items").get(0).path("enabled").asBoolean()).isTrue();
        assertThat(versions.path("items").get(1).path("tariffId").asInt()).isEqualTo(t1);
        assertThat(versions.path("items").get(1).path("enabled").asBoolean()).isFalse();

        var deleteUsed = request(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/tariffs/" + t1), staff, 409);
        assertThat(deleteUsed.path("code").asText()).isEqualTo("TARIFF_REFERENCED");
        assertThat(deleteUsed.path("message").asText()).isEqualTo("该资费已有订单引用，无法删除，可另行停用！");

        var patchBody = Map.of("enabled", true);
        var enableConflict = request(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .patch("/api/tariffs/" + t1).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(patchBody)), staff, 409);
        assertThat(enableConflict.path("code").asText()).isEqualTo("TARIFF_CONFLICT");
        assertThat(enableConflict.path("message").asText()).contains(String.valueOf(t2));

        var oldVersion = request(get("/api/tariffs/" + t1), staff, 200);
        assertThat(oldVersion.path("enabled").asBoolean()).isFalse();
        assertThat(oldVersion.path("billingRule").path("price").asText()).isEqualTo("8.00");

        var disableOnce = request(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .patch("/api/tariffs/" + t2).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}"), staff, 200);
        assertThat(disableOnce.path("enabled").asBoolean()).isFalse();
        var disableTwice = request(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .patch("/api/tariffs/" + t2).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}"), staff, 200);
        assertThat(disableTwice.path("tariffId").asInt()).isEqualTo(t2);
        assertThat(disableTwice.path("enabled").asBoolean()).isFalse();
        assertThat(tariffCount()).isEqualTo(2);

        var enableOld = request(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .patch("/api/tariffs/" + t1).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}"), staff, 200);
        assertThat(enableOld.path("enabled").asBoolean()).isTrue();

        request(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .patch("/api/tariffs/" + t1).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":false}"), staff, 200);
        request(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .patch("/api/tariffs/" + t2).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true}"), staff, 200);
        var historical = request(get("/api/tariffs/" + t1), staff, 200);
        assertThat(historical.path("enabled").asBoolean()).isFalse();
        assertThat(historical.path("billingRule").path("price").asText()).isEqualTo("8.00");
        assertThat(request(get("/api/tariffs/" + t2), staff, 200).path("billingRule").path("price").asText())
                .isEqualTo("10.00");
        assertThat(db.queryForMap("SELECT tariff_id,estimated_fee FROM send_order WHERE order_id='O1'"))
                .containsEntry("tariff_id", t1).containsEntry("estimated_fee", new BigDecimal("8.00"));
        assertThat(db.queryForMap("SELECT tariff_id,estimated_fee FROM send_order WHERE order_id='O2'"))
                .containsEntry("tariff_id", t2).containsEntry("estimated_fee", new BigDecimal("10.00"));

        var wrongFee = submit("send-orders/O1/inspection", Map.of(
                "identityResult", 1, "inspectionResult", 1, "actualWeight", "2.35", "actualFee", "10.00"), staff, 400);
        assertThat(wrongFee.path("code").asText()).isEqualTo("INVALID_CHARGE");
        assertThat(db.queryForObject("SELECT actual_fee FROM send_order WHERE order_id='O1'", BigDecimal.class)).isNull();
        var pricedByOldTariff = submit("send-orders/O1/inspection", Map.of(
                "identityResult", 1, "inspectionResult", 1, "actualWeight", "2.35", "actualFee", "8.00"), staff, 200);
        assertThat(pricedByOldTariff.path("actualFee").asText()).isEqualTo("8.00");
        assertThat(db.queryForObject("SELECT estimated_fee FROM send_order WHERE order_id='O1'", BigDecimal.class))
                .isEqualByComparingTo("8.00");

        var invalidId = request(get("/api/tariffs/0"), staff, 400);
        assertThat(invalidId.path("code").asText()).isEqualTo("INVALID_CONFIG");
        var missing = request(get("/api/tariffs/9999"), staff, 404);
        assertThat(missing.path("code").asText()).isEqualTo("TARIFF_NOT_FOUND");
    }

    @Test
    @DisplayName("TC-G02-01 补充：数值边界、跨模式多余字段与存储 JSON 严格解析")
    void boundariesAndStrictStoredJson() throws Exception {
        String staff = operator();

        var zeroFixed = submit("tariffs", fixed("中通快递", "浙江省", "文件", "0"), staff, 400);
        assertThat(zeroFixed.path("code").asText()).isEqualTo("INVALID_CONFIG");
        var zeroFirst = submit("tariffs", tariff("中通快递", "浙江省", "文件",
                billing("STEP", "firstKg", "1", "firstPrice", "0", "stepKg", "1", "stepPrice", "2")), staff, 400);
        assertThat(zeroFirst.path("code").asText()).isEqualTo("INVALID_CONFIG");

        var zeroStep = submit("tariffs", tariff("中通快递", "浙江省", "文件",
                billing("STEP", "firstKg", "0.001", "firstPrice", "0.01", "stepKg", "1", "stepPrice", "0")), staff, 201);
        assertThat(zeroStep.path("billingRule").path("firstKg").asText()).isEqualTo("0.001");
        assertThat(zeroStep.path("billingRule").path("stepPrice").asText()).isEqualTo("0.00");

        var maxPrice = submit("tariffs", fixed("中通快递", "浙江省", "衣物", "99999999.99"), staff, 201);
        assertThat(maxPrice.path("billingRule").path("price").asText()).isEqualTo("99999999.99");
        var overPrice = submit("tariffs", fixed("中通快递", "浙江省", "数码", "100000000.00"), staff, 400);
        assertThat(overPrice.path("code").asText()).isEqualTo("INVALID_CONFIG");
        var zeroWeight = submit("tariffs", tariff("中通快递", "浙江省", "日用品",
                billing("STEP", "firstKg", "0", "firstPrice", "8", "stepKg", "1", "stepPrice", "2")), staff, 400);
        assertThat(zeroWeight.path("code").asText()).isEqualTo("INVALID_CONFIG");

        var trimmedRegion = submit("tariffs", fixed("EMS", " 江苏省 ", "食品", "8"), staff, 201);
        assertThat(trimmedRegion.path("region").asText()).isEqualTo("江苏省");
        assertThat(stored(trimmedRegion.path("tariffId").asInt()).get("apply_condition"))
                .isEqualTo("{\"region\":\"江苏省\",\"itemType\":\"食品\"}");

        var fixedWithStepField = submit("tariffs", tariff("EMS", "广东省", "文件",
                billing("FIXED", "price", "8", "firstKg", "1")), staff, 400);
        assertThat(fixedWithStepField.path("code").asText()).isEqualTo("INVALID_CONFIG");
        var stepWithFixedField = submit("tariffs", tariff("EMS", "广东省", "文件",
                billing("STEP", "price", "8", "firstKg", "1", "firstPrice", "8", "stepKg", "1", "stepPrice", "2")), staff, 400);
        assertThat(stepWithFixedField.path("code").asText()).isEqualTo("INVALID_CONFIG");

        var maxWeight = submit("tariffs", tariff("EMS", "广东省", "数码",
                billing("STEP", "firstKg", "9999999.999", "firstPrice", "0.01", "stepKg", "0.001", "stepPrice", "0")), staff, 201);
        assertThat(maxWeight.path("billingRule").path("firstKg").asText()).isEqualTo("9999999.999");
        assertThat(maxWeight.path("billingRule").path("stepKg").asText()).isEqualTo("0.001");

        List<Integer> brokenIds = new ArrayList<>();
        brokenIds.add(seedTariff("顺丰速运", "{\"region\":1,\"itemType\":\"文件\"}", "{\"mode\":\"FIXED\",\"price\":\"8.00\"}", false));
        brokenIds.add(seedTariff("顺丰速运", "{\"region\":\"浙江省\",\"region\":\"江苏省\",\"itemType\":\"文件\"}",
                "{\"mode\":\"FIXED\",\"price\":\"8.00\"}", false));
        brokenIds.add(seedTariff("顺丰速运", "{\"region\":\"浙江省\",\"itemType\":\"文件\"} x",
                "{\"mode\":\"FIXED\",\"price\":\"8.00\"}", false));
        brokenIds.add(seedTariff("顺丰速运", "{\"region\":\"浙江省\",\"itemType\":\"文件\"}",
                "{\"mode\":\"FIXED\",\"price\":8}", false));
        brokenIds.add(seedTariff("顺丰速运", "{\"region\":\"浙江省\",\"itemType\":\"文件\"}",
                "{\"mode\":\"FIXED\",\"price\":\"8.00\",\"price\":\"9.00\"}", false));
        brokenIds.add(seedTariff("顺丰速运", "{\"region\":\"浙江省\",\"itemType\":\"文件\"}",
                "{\"mode\":\"FIXED\",\"price\":\"8.00\"} x", false));
        for (int id : brokenIds) {
            var rejected = request(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .patch("/api/tariffs/" + id).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"enabled\":true}"), staff, 400);
            assertThat(rejected.path("code").asText()).isEqualTo("INVALID_CONFIG");
            assertThat(stored(id).get("is_enabled")).isEqualTo(false);
        }

        int invalidRegion = seedTariff("韵达快递", "{\"region\":\"火星\",\"itemType\":\"文件\"}",
                "{\"mode\":\"FIXED\",\"price\":\"8.00\"}", true);
        var listBroken = request(get("/api/tariffs").param("carrierName", "韵达快递"), staff, 400);
        assertThat(listBroken.path("code").asText()).isEqualTo("INVALID_CONFIG");
        assertThat(listBroken.path("message").asText()).contains(String.valueOf(invalidRegion));
        var getBroken = request(get("/api/tariffs/" + invalidRegion), staff, 400);
        assertThat(getBroken.path("code").asText()).isEqualTo("INVALID_CONFIG");
        assertThat(getBroken.path("message").asText()).contains(String.valueOf(invalidRegion));
    }

    private record Reply(int status, JsonNode body) {}

    private Reply callTariff(String path, Object body) throws Exception {
        var result = mvc.perform(post("/api/" + path).contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + staffToken)
                .content(json.writeValueAsBytes(body))).andReturn().getResponse();
        return new Reply(result.getStatus(), json.readTree(result.getContentAsByteArray()));
    }

    private String staffToken;

    @Test
    @DisplayName("TC-G02-03 并发新增和升版失败")
    void concurrentAndRollback() throws Exception {
        staffToken = operator();
        db.execute("""
                CREATE OR REPLACE FUNCTION pause_tariff() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.carrier_name='顺丰速运' THEN PERFORM pg_sleep(0.2); END IF;
                    RETURN NEW;
                END $$;
                CREATE TRIGGER pause_tariff_insert BEFORE INSERT ON tariff_standard
                    FOR EACH ROW EXECUTE FUNCTION pause_tariff();
                """);
        try {
            var gate = new CountDownLatch(1);
            try (var pool = Executors.newFixedThreadPool(2)) {
                Callable<Reply> first = () -> {
                    gate.await();
                    return callTariff("tariffs", fixed("顺丰速运", "全部", "文件", "8"));
                };
                Callable<Reply> second = () -> {
                    gate.await();
                    return callTariff("tariffs", fixed("顺丰速运", "全部", "文件", "9"));
                };
                var f1 = pool.submit(first);
                var f2 = pool.submit(second);
                gate.countDown();
                List<Reply> replies = new ArrayList<>(List.of(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS)));
                var created = replies.stream().filter(r -> r.status() == 201).toList();
                var conflicted = replies.stream().filter(r -> r.status() == 409).toList();
                assertThat(created).hasSize(1);
                assertThat(conflicted).hasSize(1);
                int winner = created.getFirst().body().path("tariffId").asInt();
                assertThat(conflicted.getFirst().body().path("code").asText()).isEqualTo("TARIFF_CONFLICT");
                assertThat(conflicted.getFirst().body().path("message").asText()).contains(String.valueOf(winner));
                assertThat(db.queryForObject("SELECT count(*) FROM tariff_standard WHERE carrier_name='顺丰速运'", Integer.class)).isOne();

                db.execute("""
                        CREATE OR REPLACE FUNCTION fail_tariff_11() RETURNS trigger LANGUAGE plpgsql AS $$
                        BEGIN
                            IF NEW.billing_rule LIKE '%11.00%' THEN RAISE EXCEPTION '模拟新版本保存失败'; END IF;
                            RETURN NEW;
                        END $$;
                        CREATE TRIGGER fail_tariff_insert BEFORE INSERT ON tariff_standard
                            FOR EACH ROW EXECUTE FUNCTION fail_tariff_11();
                        """);
                try {
                    var failed = submit("tariffs/" + winner, fixed("顺丰速运", "全部", "文件", "11"), staffToken, 500);
                    assertThat(failed.path("code").asText()).isEqualTo("SAVE_FAILED");
                    assertThat(failed.path("message").asText()).isEqualTo("提交失败，请重试！");
                } finally {
                    db.execute("DROP TRIGGER fail_tariff_insert ON tariff_standard; DROP FUNCTION fail_tariff_11()");
                }
                assertThat(tariffCount()).isOne();
                assertThat(stored(winner).get("is_enabled")).isEqualTo(true);
                assertThat(stored(winner).get("billing_rule")).isIn(
                        "{\"mode\":\"FIXED\",\"price\":\"8.00\"}", "{\"mode\":\"FIXED\",\"price\":\"9.00\"}");

                var removed = request(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/tariffs/" + winner), staffToken, 200);
                assertThat(removed.path("tariffId").asInt()).isEqualTo(winner);
                var none = request(get("/api/tariffs").param("carrierName", "顺丰速运"), staffToken, 200);
                assertThat(none.path("total").asInt()).isZero();
                assertThat(tariffCount()).isZero();
            }
        } finally {
            db.execute("DROP TRIGGER IF EXISTS pause_tariff_insert ON tariff_standard; DROP FUNCTION IF EXISTS pause_tariff()");
        }
    }
}
