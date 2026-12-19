package cn.cubby.basedata;

import cn.cubby.AcceptanceTest;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class BasedataTest extends AcceptanceTest {

    private void shelf(String shelfNo, int layerNo, int storedCount) {
        db.update("INSERT INTO shelf_location(shelf_no,layer_no,stored_count) VALUES (?,?,?)",
                shelfNo, layerNo, storedCount);
    }

    private void parcel(String parcelId, String shelfNo, int layerNo, String suffix, int status, boolean occupying) {
        var inbound = LocalDateTime.of(2026, 6, 1, 10, 0, 0);
        db.update("""
                INSERT INTO parcel(parcel_id,carrier_name,waybill_no,recipient_mobile,shelf_no,layer_no,
                    packaging_status,inbound_time,pickup_suffix,parcel_status,keep_hours,expire_time,remind_time,
                    shelved_time,is_occupying,inbound_oper_id)
                VALUES (?,'EMS',?,'13800000000',?,?,0,?,?,?,24,?,?,?,?, 'OP01')
                """, parcelId, "WB-" + parcelId, shelfNo, layerNo, inbound, suffix, status,
                inbound.plusHours(24), inbound.plusHours(1),
                occupying || status == 2 ? inbound.plusMinutes(5) : null, occupying);
    }

    private int storedCount(String shelfNo, int layerNo) {
        return db.queryForObject("SELECT stored_count FROM shelf_location WHERE shelf_no=? AND layer_no=?",
                Integer.class, shelfNo, layerNo);
    }

    @Test
    @DisplayName("TC-G01-01 占用库位删除限制")
    void deleteRestrictions() throws Exception {
        shelf("01", 2, 1);
        shelf("01", 3, 0);
        shelf("01", 4, 0);
        parcel("P1", "01", 2, "0001", 0, true);   // 已上架在库
        parcel("P2", "01", 3, "0002", 0, false);  // 已登记未上架
        parcel("P3", "01", 4, "0003", 2, false);  // 已出库历史记录
        String staff = operator();

        var inStockShelved = submit("shelf-locations/remove", Map.of("shelfNo", "01", "layerNo", 2), staff, 409);
        assertThat(inStockShelved.path("code").asText()).isEqualTo("IN_STOCK_DELETE");
        assertThat(inStockShelved.path("message").asText()).isEqualTo("该库位仍有在库包裹，无法删除！");
        var inStockUnshelved = submit("shelf-locations/remove", Map.of("shelfNo", "01", "layerNo", 3), staff, 409);
        assertThat(inStockUnshelved.path("code").asText()).isEqualTo("IN_STOCK_DELETE");
        assertThat(storedCount("01", 2)).isEqualTo(1);
        assertThat(storedCount("01", 3)).isZero();

        var renumber = submit("shelf-locations/renumber", Map.of(
                "original", Map.of("shelfNo", "01", "layerNo", 4),
                "target", Map.of("shelfNo", "01", "layerNo", 5)), staff, 409);
        assertThat(renumber.path("code").asText()).isEqualTo("HISTORY_EXISTS");
        assertThat(renumber.path("message").asText()).isEqualTo("该库位有历史包裹记录，无法改号或删除！");
        var remove = submit("shelf-locations/remove", Map.of("shelfNo", "01", "layerNo", 4), staff, 409);
        assertThat(remove.path("code").asText()).isEqualTo("HISTORY_EXISTS");

        assertThat(db.queryForObject("SELECT count(*) FROM shelf_location WHERE shelf_no='01' AND layer_no=4",
                Integer.class)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM shelf_location WHERE shelf_no='01' AND layer_no=5",
                Integer.class)).isZero();
    }

    @Test
    @DisplayName("TC-G01-02 货架层新增与改号")
    void createAndRenumber() throws Exception {
        String staff = operator();
        String student = register("13800000005");
        Map<String, Object> valid = Map.of("shelfNo", "01", "layerNo", 1);

        var body = json.writeValueAsBytes(valid);
        request(post("/api/shelf-locations").contentType(MediaType.APPLICATION_JSON).content(body), null, 401);
        var forbidden = submit("shelf-locations", valid, student, 403);
        assertThat(forbidden.path("code").asText()).isEqualTo("STAFF_ONLY");
        assertThat(db.queryForObject("SELECT count(*) FROM shelf_location", Integer.class)).isZero();

        List<Map<String, Object>> invalid = List.of(
                Map.of("shelfNo", "0-1", "layerNo", 1),
                Map.of("shelfNo", " 01", "layerNo", 1),
                Map.of("shelfNo", "01 ", "layerNo", 1),
                Map.of("shelfNo", "123456789012345678901", "layerNo", 1),
                Map.of("shelfNo", "01", "layerNo", 0),
                Map.of("shelfNo", "01", "layerNo", 32768),
                Map.of("shelfNo", "01", "layerNo", 1, "storedCount", 9));
        for (var input : invalid) {
            var error = submit("shelf-locations", input, staff, 400);
            assertThat(error.path("code").asText()).as("%s", input).isEqualTo("INVALID_CONFIG");
        }
        assertThat(db.queryForObject("SELECT count(*) FROM shelf_location", Integer.class)).isZero();

        long begin = System.nanoTime();
        var created = submit("shelf-locations", Map.of("shelfNo", "01", "layerNo", 32767), staff, 201);
        long elapsedMillis = (System.nanoTime() - begin) / 1_000_000;
        assertThat(elapsedMillis).isLessThan(2000);
        assertThat(created.path("shelfNo").asText()).isEqualTo("01");
        assertThat(created.path("layerNo").asInt()).isEqualTo(32767);
        assertThat(created.path("storedCount").asInt()).isZero();

        var duplicate = submit("shelf-locations", Map.of("shelfNo", "01", "layerNo", 32767), staff, 409);
        assertThat(duplicate.path("code").asText()).isEqualTo("SHELF_EXISTS");
        assertThat(duplicate.path("message").asText()).isEqualTo("库位已存在");

        var renamed = submit("shelf-locations/renumber", Map.of(
                "original", Map.of("shelfNo", "01", "layerNo", 32767),
                "target", Map.of("shelfNo", "01", "layerNo", 1)), staff, 200);
        assertThat(renamed.path("shelfNo").asText()).isEqualTo("01");
        assertThat(renamed.path("layerNo").asInt()).isEqualTo(1);
        assertThat(renamed.path("storedCount").asInt()).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM shelf_location WHERE layer_no IN (1, 32767)",
                Integer.class)).isEqualTo(1);

        var removed = submit("shelf-locations/remove", Map.of("shelfNo", "01", "layerNo", 1), staff, 200);
        assertThat(removed.path("shelfNo").asText()).isEqualTo("01");
        assertThat(removed.path("layerNo").asInt()).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM shelf_location", Integer.class)).isZero();
    }

    @Test
    @DisplayName("TC-G01-03 区域查询与三数盘点")
    void queryAndInventory() throws Exception {
        shelf("S01", 1, 2);
        shelf("S02", 1, 0);
        shelf("S03", 1, 0);
        shelf("M01", 1, 0);
        parcel("P1", "S01", 1, "0001", 0, true);
        String staff = operator();

        var page = request(get("/api/shelf-locations")
                .param("fromShelf", "S01").param("toShelf", "S02").param("layerNo", "1"), staff, 200);
        assertThat(page.path("items")).hasSize(2);
        assertThat(page.path("items").get(0).path("shelfNo").asText()).isEqualTo("S01");
        assertThat(page.path("items").get(1).path("shelfNo").asText()).isEqualTo("S02");
        assertThat(page.path("shelfCount").asInt()).isEqualTo(2);
        assertThat(page.path("layerCount").asInt()).isEqualTo(2);
        assertThat(page.path("storedTotal").asInt()).isEqualTo(2);

        var empty = request(get("/api/shelf-locations")
                .param("fromShelf", "S01").param("toShelf", "S02").param("layerNo", "2"), staff, 200);
        assertThat(empty.path("items")).isEmpty();
        assertThat(empty.path("shelfCount").asInt()).isZero();
        assertThat(empty.path("layerCount").asInt()).isZero();
        assertThat(empty.path("storedTotal").asInt()).isZero();

        var reversed = request(get("/api/shelf-locations")
                .param("fromShelf", "S02").param("toShelf", "S01"), staff, 400);
        assertThat(reversed.path("code").asText()).isEqualTo("INVALID_CONFIG");

        var negative = submit("shelf-locations/inventory",
                Map.of("shelfNo", "S01", "layerNo", 1, "actualCount", -1), staff, 400);
        assertThat(negative.path("code").asText()).isEqualTo("INVALID_CONFIG");

        var mismatch = submit("shelf-locations/inventory",
                Map.of("shelfNo", "S01", "layerNo", 1, "actualCount", 1), staff, 200);
        assertThat(mismatch.path("storedCount").asInt()).isEqualTo(2);
        assertThat(mismatch.path("occupyingCount").asInt()).isEqualTo(1);
        assertThat(mismatch.path("actualCount").asInt()).isEqualTo(1);
        assertThat(mismatch.path("matched").asBoolean()).isFalse();
        assertThat(storedCount("S01", 1)).isEqualTo(2);

        var matched = submit("shelf-locations/inventory",
                Map.of("shelfNo", "S02", "layerNo", 1, "actualCount", 0), staff, 200);
        assertThat(matched.path("storedCount").asInt()).isZero();
        assertThat(matched.path("occupyingCount").asInt()).isZero();
        assertThat(matched.path("actualCount").asInt()).isZero();
        assertThat(matched.path("matched").asBoolean()).isTrue();
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("TC-G01-04 核对差异后重算存量")
    void recountAfterMismatch(CapturedOutput output) throws Exception {
        shelf("01", 1, 2);
        parcel("P1", "01", 1, "0001", 0, true);
        String staff = operator();

        // 登记 2 件但仅 P1 占用，出库前的盘点给出错误的实盘件数：仅列差异，不改存量。
        var mismatch = submit("shelf-locations/inventory",
                Map.of("shelfNo", "01", "layerNo", 1, "actualCount", 3), staff, 200);
        assertThat(mismatch.path("storedCount").asInt()).isEqualTo(2);
        assertThat(mismatch.path("occupyingCount").asInt()).isEqualTo(1);
        assertThat(mismatch.path("actualCount").asInt()).isEqualTo(3);
        assertThat(mismatch.path("matched").asBoolean()).isFalse();
        assertThat(storedCount("01", 1)).isEqualTo(2);

        var recounted = submit("shelf-locations/recount", Map.of("shelfNo", "01", "layerNo", 1), staff, 200);
        assertThat(recounted.path("previousCount").asInt()).isEqualTo(2);
        assertThat(recounted.path("storedCount").asInt()).isEqualTo(1);
        assertThat(recounted.path("operId").asText()).isEqualTo("OP01");
        assertThat(storedCount("01", 1)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT is_occupying FROM parcel WHERE parcel_id='P1'", Boolean.class)).isTrue();
        assertThat(output.getAll()).contains("重算库位存量", "operId=OP01", "previousCount=2", "storedCount=1",
                "time=", "shelfNo=01", "layerNo=1");

        var missing = submit("shelf-locations/recount", Map.of("shelfNo", "09", "layerNo", 1), staff, 404);
        assertThat(missing.path("code").asText()).isEqualTo("SHELF_NOT_FOUND");
        var invalid = submit("shelf-locations/recount", Map.of("shelfNo", "01", "layerNo", 0), staff, 400);
        assertThat(invalid.path("code").asText()).isEqualTo("INVALID_LOCATION");
        assertThat(invalid.path("message").asText()).isEqualTo("请核对货架号和层号！");

        var after = request(get("/api/shelf-locations").param("shelfNo", "01").param("layerNo", "1"), staff, 200);
        assertThat(after.path("items").get(0).path("storedCount").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("G01 改号引用保护、重复组合与嵌套多余字段")
    void renumberGuards() throws Exception {
        shelf("01", 1, 1);
        shelf("02", 1, 2);
        shelf("03", 1, 0);
        shelf("04", 1, 0);
        shelf("04", 2, 0);
        parcel("P1", "01", 1, "0001", 0, true);
        String staff = operator();

        var inStock = submit("shelf-locations/renumber", Map.of(
                "original", Map.of("shelfNo", "01", "layerNo", 1),
                "target", Map.of("shelfNo", "01", "layerNo", 9)), staff, 409);
        assertThat(inStock.path("code").asText()).isEqualTo("IN_STOCK_RENUMBER");
        assertThat(inStock.path("message").asText()).isEqualTo("该库位仍有在库包裹，无法改号！");

        var nonzero = submit("shelf-locations/renumber", Map.of(
                "original", Map.of("shelfNo", "02", "layerNo", 1),
                "target", Map.of("shelfNo", "02", "layerNo", 9)), staff, 409);
        assertThat(nonzero.path("code").asText()).isEqualTo("COUNT_NONZERO");
        assertThat(nonzero.path("message").asText()).isEqualTo("库位存量不为零，请先盘点！");

        var unchanged = submit("shelf-locations/renumber", Map.of(
                "original", Map.of("shelfNo", "03", "layerNo", 1),
                "target", Map.of("shelfNo", "03", "layerNo", 1)), staff, 409);
        assertThat(unchanged.path("code").asText()).isEqualTo("UNCHANGED");
        assertThat(unchanged.path("message").asText()).isEqualTo("请选择不同的货架号或层号！");

        var exists = submit("shelf-locations/renumber", Map.of(
                "original", Map.of("shelfNo", "04", "layerNo", 1),
                "target", Map.of("shelfNo", "04", "layerNo", 2)), staff, 409);
        assertThat(exists.path("code").asText()).isEqualTo("SHELF_EXISTS");
        assertThat(exists.path("message").asText()).isEqualTo("库位已存在");

        var nestedOriginal = submit("shelf-locations/renumber", Map.of(
                "original", Map.of("shelfNo", "03", "layerNo", 1, "storedCount", 9),
                "target", Map.of("shelfNo", "03", "layerNo", 2)), staff, 400);
        assertThat(nestedOriginal.path("code").asText()).isEqualTo("INVALID_CONFIG");
        assertThat(nestedOriginal.path("message").asText()).contains("存量");
        var nestedTarget = submit("shelf-locations/renumber", Map.of(
                "original", Map.of("shelfNo", "03", "layerNo", 1),
                "target", Map.of("shelfNo", "03", "layerNo", 2, "storedCount", 9)), staff, 400);
        assertThat(nestedTarget.path("code").asText()).isEqualTo("INVALID_CONFIG");

        assertThat(storedCount("01", 1)).isEqualTo(1);
        assertThat(storedCount("02", 1)).isEqualTo(2);
        assertThat(db.queryForObject("SELECT count(*) FROM shelf_location WHERE shelf_no='03'", Integer.class)).isOne();
        assertThat(db.queryForObject("SELECT count(*) FROM shelf_location WHERE shelf_no='03' AND layer_no=2",
                Integer.class)).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM shelf_location WHERE shelf_no='04' AND layer_no=1",
                Integer.class)).isOne();
    }

    @Test
    @DisplayName("G01 区域范围异常与自助机权限")
    void rangeValidationAndDeviceForbidden() throws Exception {
        shelf("S01", 1, 0);
        shelf("S02", 1, 0);
        String staff = operator();
        String device = submit("device-sessions", Map.of("deviceId", "KIOSK-01", "credential", "device-test"),
                null, 200).get("accessToken").asText();
        var forbidden = request(get("/api/shelf-locations"), device, 403);
        assertThat(forbidden.path("code").asText()).isEqualTo("STAFF_ONLY");
        assertThat(forbidden.path("message").asText()).isEqualTo("无操作权限");

        var singleSide = request(get("/api/shelf-locations").param("fromShelf", "S01"), staff, 400);
        assertThat(singleSide.path("code").asText()).isEqualTo("INVALID_CONFIG");
        var differentPrefix = request(get("/api/shelf-locations")
                .param("fromShelf", "S01").param("toShelf", "M02"), staff, 400);
        assertThat(differentPrefix.path("code").asText()).isEqualTo("INVALID_CONFIG");
        var differentWidth = request(get("/api/shelf-locations")
                .param("fromShelf", "S01").param("toShelf", "S2"), staff, 400);
        assertThat(differentWidth.path("code").asText()).isEqualTo("INVALID_CONFIG");
        var noDigits = request(get("/api/shelf-locations")
                .param("fromShelf", "S").param("toShelf", "S"), staff, 400);
        assertThat(noDigits.path("code").asText()).isEqualTo("INVALID_CONFIG");
        assertThat(noDigits.path("message").asText()).contains("数字结尾");

        var matched = request(get("/api/shelf-locations")
                .param("fromShelf", "S01").param("toShelf", "S01"), staff, 200);
        assertThat(matched.path("items")).hasSize(1);
        assertThat(matched.path("items").get(0).path("shelfNo").asText()).isEqualTo("S01");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("G01 重算写入失败回滚且不记录成功日志")
    void recountFailureRollsBackWithoutLog(CapturedOutput output) throws Exception {
        shelf("05", 1, 2);
        parcel("P5", "05", 1, "0005", 0, true);
        String staff = operator();
        db.execute("""
                CREATE OR REPLACE FUNCTION fail_recount_update() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.shelf_no='05' AND NEW.layer_no=1 THEN RAISE EXCEPTION '模拟重算失败'; END IF;
                    RETURN NEW;
                END $$;
                CREATE TRIGGER fail_recount_update BEFORE UPDATE ON shelf_location
                    FOR EACH ROW EXECUTE FUNCTION fail_recount_update();
                """);
        try {
            var failed = submit("shelf-locations/recount", Map.of("shelfNo", "05", "layerNo", 1), staff, 500);
            assertThat(failed.path("code").asText()).isEqualTo("RECOUNT_FAILED");
            assertThat(failed.path("message").asText()).isEqualTo("存量重算失败，请重试！");
            assertThat(storedCount("05", 1)).isEqualTo(2);
            assertThat(output.getAll()).doesNotContain("重算库位存量");
        } finally {
            db.execute("DROP TRIGGER IF EXISTS fail_recount_update ON shelf_location; DROP FUNCTION IF EXISTS fail_recount_update()");
        }
    }
}
