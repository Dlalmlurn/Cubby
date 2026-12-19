package cn.cubby.basedata;

import cn.cubby.AcceptanceTest;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

class ShelfImportTest extends AcceptanceTest {

    private JsonNode upload(String token, String content, int status) throws Exception {
        return upload(token, content.getBytes(StandardCharsets.UTF_8), status);
    }

    private JsonNode upload(String token, byte[] bytes, int status) throws Exception {
        var file = new MockMultipartFile("file", "shelves.csv", "text/csv", bytes);
        return request(multipart("/api/shelf-locations/imports").file(file), token, status);
    }

    private int shelfCount() {
        return db.queryForObject("SELECT count(*) FROM shelf_location", Integer.class);
    }

    @Test
    @DisplayName("TC-G03-01 批量导入逐行处理")
    void rowByRowImport() throws Exception {
        db.update("INSERT INTO shelf_location(shelf_no,layer_no,stored_count) VALUES ('01',1,3)");
        db.execute("""
                CREATE OR REPLACE FUNCTION fail_import_03() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.shelf_no='03' AND NEW.layer_no=1 THEN RAISE EXCEPTION '模拟写入失败'; END IF;
                    RETURN NEW;
                END $$;
                CREATE TRIGGER fail_import_03 BEFORE INSERT ON shelf_location
                    FOR EACH ROW EXECUTE FUNCTION fail_import_03();
                """);
        try {
            String staff = operator();
            String csv = """
                    货架号,层号
                    01,1
                    02,1
                    02,1
                    02,0
                    03,1
                    04,1
                    """;
            var result = upload(staff, csv, 200);
            assertThat(result.path("added").asInt()).isEqualTo(2);
            assertThat(result.path("skipped").asInt()).isEqualTo(2);
            assertThat(result.path("failed").asInt()).isEqualTo(2);
            var rows = result.path("rows");
            assertThat(rows).hasSize(6);
            assertThat(rows.get(0).path("line").asInt()).isEqualTo(2);
            assertThat(rows.get(0).path("status").asText()).isEqualTo("SKIPPED");
            assertThat(rows.get(1).path("line").asInt()).isEqualTo(3);
            assertThat(rows.get(1).path("status").asText()).isEqualTo("ADDED");
            assertThat(rows.get(2).path("line").asInt()).isEqualTo(4);
            assertThat(rows.get(2).path("status").asText()).isEqualTo("SKIPPED");
            assertThat(rows.get(3).path("line").asInt()).isEqualTo(5);
            assertThat(rows.get(3).path("status").asText()).isEqualTo("FAILED");
            assertThat(rows.get(3).path("reason").asText()).contains("层号");
            assertThat(rows.get(4).path("line").asInt()).isEqualTo(6);
            assertThat(rows.get(4).path("status").asText()).isEqualTo("FAILED");
            assertThat(rows.get(4).path("reason").asText()).contains("写入");
            assertThat(rows.get(5).path("line").asInt()).isEqualTo(7);
            assertThat(rows.get(5).path("status").asText()).isEqualTo("ADDED");

            var page = request(get("/api/shelf-locations")
                    .param("fromShelf", "01").param("toShelf", "04").param("layerNo", "1"), staff, 200);
            assertThat(page.path("items")).hasSize(3);
            assertThat(page.path("items").get(0).path("shelfNo").asText()).isEqualTo("01");
            assertThat(page.path("items").get(0).path("storedCount").asInt()).isEqualTo(3);
            assertThat(page.path("items").get(1).path("shelfNo").asText()).isEqualTo("02");
            assertThat(page.path("items").get(1).path("storedCount").asInt()).isZero();
            assertThat(page.path("items").get(2).path("shelfNo").asText()).isEqualTo("04");
            assertThat(page.path("items").get(2).path("storedCount").asInt()).isZero();
            assertThat(db.queryForObject("SELECT count(*) FROM shelf_location WHERE shelf_no='03'", Integer.class)).isZero();
        } finally {
            db.execute("DROP TRIGGER IF EXISTS fail_import_03 ON shelf_location; DROP FUNCTION IF EXISTS fail_import_03()");
        }
    }

    @Test
    @DisplayName("TC-G03-02 文件结构与导入权限")
    void fileStructureAndPermission() throws Exception {
        String staff = operator();
        String student = register("13800000005");

        var forbidden = upload(student, "货架号,层号", 403);
        assertThat(forbidden.path("code").asText()).isEqualTo("STAFF_ONLY");
        assertThat(shelfCount()).isZero();

        var reversed = upload(staff, "层号,货架号\n01,1\n", 400);
        assertThat(reversed.path("code").asText()).isEqualTo("INVALID_FILE");
        assertThat(reversed.path("message").asText()).isEqualTo("请上传表头为“货架号,层号”的 UTF-8 CSV 文件！");
        assertThat(shelfCount()).isZero();

        var headerOnly = upload(staff, "货架号,层号", 200);
        assertThat(headerOnly.path("added").asInt()).isZero();
        assertThat(headerOnly.path("skipped").asInt()).isZero();
        assertThat(headerOnly.path("failed").asInt()).isZero();
        assertThat(headerOnly.path("rows")).isEmpty();

        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] body = "货架号,层号\r\n01,1\r\n02,2\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, bytes, 0, bom.length);
        System.arraycopy(body, 0, bytes, bom.length, body.length);
        var imported = upload(staff, bytes, 200);
        assertThat(imported.path("added").asInt()).isEqualTo(2);
        assertThat(imported.path("skipped").asInt()).isZero();
        assertThat(imported.path("failed").asInt()).isZero();
        assertThat(imported.path("rows")).hasSize(2);
        assertThat(imported.path("rows").get(0).path("line").asInt()).isEqualTo(2);
        assertThat(imported.path("rows").get(0).path("status").asText()).isEqualTo("ADDED");
        assertThat(imported.path("rows").get(1).path("line").asInt()).isEqualTo(3);
        assertThat(db.queryForMap("SELECT stored_count FROM shelf_location WHERE shelf_no='01' AND layer_no=1"))
                .containsEntry("stored_count", 0);
        assertThat(db.queryForMap("SELECT stored_count FROM shelf_location WHERE shelf_no='02' AND layer_no=2"))
                .containsEntry("stored_count", 0);

        var badQuote = upload(staff, "货架号,层号\n\"01,1\n", 400);
        assertThat(badQuote.path("code").asText()).isEqualTo("INVALID_FILE");
        byte[] badBytes = "货架号,层号\n".getBytes(StandardCharsets.UTF_8);
        byte[] invalid = new byte[badBytes.length + 2];
        System.arraycopy(badBytes, 0, invalid, 0, badBytes.length);
        invalid[badBytes.length] = (byte) 0xC3;
        invalid[badBytes.length + 1] = 0x28;
        var badEncoding = upload(staff, invalid, 400);
        assertThat(badEncoding.path("code").asText()).isEqualTo("INVALID_FILE");
        assertThat(shelfCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("G03 空行、列数、层号错误与带引号字段")
    void invalidRowsAndQuotedFields() throws Exception {
        String staff = operator();
        String csv = "货架号,层号\n\n05,1\n06\n07,0\n08,32768\n09,abc\n10, 1\n11,1\n";
        var result = upload(staff, csv, 200);
        assertThat(result.path("added").asInt()).isEqualTo(2);
        assertThat(result.path("failed").asInt()).isEqualTo(6);
        assertThat(result.path("skipped").asInt()).isZero();
        var rows = result.path("rows");
        assertThat(rows).hasSize(8);
        assertThat(rows.get(0).path("line").asInt()).isEqualTo(2);
        assertThat(rows.get(0).path("status").asText()).isEqualTo("FAILED");
        assertThat(rows.get(0).path("reason").asText()).contains("空行");
        assertThat(rows.get(1).path("status").asText()).isEqualTo("ADDED");
        assertThat(rows.get(2).path("reason").asText()).contains("列数");
        for (int i = 3; i <= 6; i++) {
            assertThat(rows.get(i).path("status").asText()).isEqualTo("FAILED");
            assertThat(rows.get(i).path("reason").asText()).contains("层号");
        }
        assertThat(rows.get(7).path("status").asText()).isEqualTo("ADDED");
        assertThat(shelfCount()).isEqualTo(2);
        assertThat(db.queryForObject("SELECT count(*) FROM shelf_location WHERE shelf_no='05' AND layer_no=1",
                Integer.class)).isOne();
        assertThat(db.queryForObject("SELECT count(*) FROM shelf_location WHERE shelf_no='11' AND layer_no=1",
                Integer.class)).isOne();

        String quoted = "货架号,层号\n\"Q1\",1\n\"Q2\"\"X\",2\n";
        var parsed = upload(staff, quoted, 200);
        assertThat(parsed.path("added").asInt()).isEqualTo(2);
        assertThat(parsed.path("failed").asInt()).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM shelf_location WHERE shelf_no='Q1' AND layer_no=1",
                Integer.class)).isOne();
        assertThat(db.queryForObject("SELECT count(*) FROM shelf_location WHERE shelf_no='Q2\"X' AND layer_no=2",
                Integer.class)).isOne();
    }

    @Test
    @DisplayName("G03 整份拒绝、原子性与匿名/自助机权限")
    void malformedFileAndAccess() throws Exception {
        String staff = operator();
        var empty = upload(staff, new byte[0], 400);
        assertThat(empty.path("code").asText()).isEqualTo("INVALID_FILE");

        var multiline = upload(staff, "货架号,层号\n\"01\n02\",1\n", 400);
        assertThat(multiline.path("code").asText()).isEqualTo("INVALID_FILE");

        var partial = upload(staff, "货架号,层号\n20,1\n\"21,2\n", 400);
        assertThat(partial.path("code").asText()).isEqualTo("INVALID_FILE");
        assertThat(shelfCount()).isZero();

        var anonymous = upload(null, "货架号,层号", 401);
        assertThat(anonymous.path("code").asText()).isEqualTo("UNAUTHORIZED");

        String device = submit("device-sessions", Map.of("deviceId", "KIOSK-01", "credential", "device-test"),
                null, 200).get("accessToken").asText();
        var forbidden = upload(device, "货架号,层号", 403);
        assertThat(forbidden.path("code").asText()).isEqualTo("STAFF_ONLY");
        assertThat(forbidden.path("message").asText()).isEqualTo("无操作权限");
    }
}
