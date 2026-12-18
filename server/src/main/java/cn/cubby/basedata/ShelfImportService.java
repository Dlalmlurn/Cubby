package cn.cubby.basedata;

import cn.cubby.api.model.ShelfLocationsImportsPost200Response;
import cn.cubby.api.model.ShelfLocationsImportsPost200ResponseRowsInner;
import cn.cubby.common.BusinessException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import static cn.cubby.common.ErrorCode.INVALID_FILE;

/** G03 批量导入货架层。 */
@Service
class ShelfImportService {
    private static final String HEADER = "货架号,层号";

    private final JdbcTemplate db;
    private final TransactionTemplate tx;

    ShelfImportService(JdbcTemplate db, TransactionTemplate tx) {
        this.db = db;
        this.tx = tx;
    }

    private static BusinessException invalidFile() {
        return new BusinessException(400, INVALID_FILE, "请上传表头为“货架号,层号”的 UTF-8 CSV 文件！");
    }

    ShelfLocationsImportsPost200Response importFile(MultipartFile file) {
        if (file == null || file.isEmpty()) throw invalidFile();
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw invalidFile();
        }
        String text = decode(bytes);
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        List<String> lines = new ArrayList<>(Arrays.asList(text.split("\n", -1)));
        if (!lines.isEmpty() && lines.getLast().isEmpty()) lines.removeLast();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.endsWith("\r")) lines.set(i, line.substring(0, line.length() - 1));
        }
        if (lines.isEmpty() || !HEADER.equals(lines.getFirst())) throw invalidFile();

        // 先整份校验 CSV 结构，引号不成对时不能留下已导入的行。
        List<List<String>> parsed = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isEmpty()) {
                parsed.add(null);
                continue;
            }
            List<String> fields = parseCsv(line);
            if (fields == null) throw invalidFile();
            parsed.add(fields);
        }

        int added = 0;
        int skipped = 0;
        int failed = 0;
        List<ShelfLocationsImportsPost200ResponseRowsInner> rows = new ArrayList<>();
        for (int i = 0; i < parsed.size(); i++) {
            int lineNo = i + 2;
            List<String> fields = parsed.get(i);
            if (fields == null) {
                failed++;
                rows.add(failedRow(lineNo, "空行"));
                continue;
            }
            if (fields.size() != 2) {
                failed++;
                rows.add(failedRow(lineNo, "列数不为 2"));
                continue;
            }
            String shelfNo = fields.get(0);
            if (!validShelfNo(shelfNo)) {
                failed++;
                rows.add(failedRow(lineNo, "货架号格式错误"));
                continue;
            }
            Integer layerNo = parseLayer(fields.get(1));
            if (layerNo == null) {
                failed++;
                rows.add(failedRow(lineNo, "层号无效"));
                continue;
            }
            try {
                Integer inserted = tx.execute(status -> db.update("""
                        INSERT INTO shelf_location(shelf_no,layer_no,stored_count) VALUES (?,?,0)
                        ON CONFLICT (shelf_no,layer_no) DO NOTHING
                        """, shelfNo, layerNo));
                if (inserted != null && inserted > 0) {
                    added++;
                    rows.add(new ShelfLocationsImportsPost200ResponseRowsInner(lineNo,
                            ShelfLocationsImportsPost200ResponseRowsInner.StatusEnum.ADDED));
                } else {
                    skipped++;
                    rows.add(new ShelfLocationsImportsPost200ResponseRowsInner(lineNo,
                            ShelfLocationsImportsPost200ResponseRowsInner.StatusEnum.SKIPPED));
                }
            } catch (DataAccessException | TransactionException ex) {
                failed++;
                rows.add(failedRow(lineNo, "写入失败"));
            }
        }
        return new ShelfLocationsImportsPost200Response(added, skipped, failed, rows);
    }

    private static ShelfLocationsImportsPost200ResponseRowsInner failedRow(int line, String reason) {
        var row = new ShelfLocationsImportsPost200ResponseRowsInner(line,
                ShelfLocationsImportsPost200ResponseRowsInner.StatusEnum.FAILED);
        row.setReason(reason);
        return row;
    }

    private static String decode(byte[] bytes) {
        var decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) {
            throw invalidFile();
        }
    }

    private static boolean validShelfNo(String shelfNo) {
        return shelfNo != null && !shelfNo.isEmpty() && shelfNo.length() <= 20
                && shelfNo.equals(shelfNo.strip()) && shelfNo.indexOf('-') < 0;
    }

    private static Integer parseLayer(String text) {
        if (text == null || !text.matches("[0-9]{1,5}")) return null;
        int value = Integer.parseInt(text);
        return value >= 1 && value <= 32767 ? value : null;
    }

    /** 按 CSV 规则拆分一行；引号不成对或位置错误返回 null。 */
    private static List<String> parseCsv(String line) {
        List<String> fields = new ArrayList<>();
        var current = new StringBuilder();
        boolean quoted = false;
        boolean closed = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        current.append('"');
                        i++;
                    } else {
                        quoted = false;
                        closed = true;
                    }
                } else {
                    current.append(c);
                }
            } else if (closed) {
                if (c == ',') {
                    fields.add(current.toString());
                    current.setLength(0);
                    closed = false;
                } else {
                    return null;
                }
            } else if (c == '"') {
                if (current.length() != 0) return null;
                quoted = true;
            } else if (c == ',') {
                fields.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        if (quoted) return null;
        fields.add(current.toString());
        return fields;
    }
}
