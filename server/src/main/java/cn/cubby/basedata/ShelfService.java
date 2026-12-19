package cn.cubby.basedata;

import cn.cubby.api.model.*;
import cn.cubby.common.BusinessException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import static cn.cubby.common.ErrorCode.*;

/** G01 货架层维护与盘点。 */
@Service
class ShelfService {
    private static final Logger log = LoggerFactory.getLogger(ShelfService.class);

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Clock clock;

    ShelfService(JdbcTemplate db, TransactionTemplate tx, Clock clock) {
        this.db = db;
        this.tx = tx;
        this.clock = clock;
    }

    private record Key(String shelfNo, int layerNo) {}
    private record Row(String shelfNo, int layerNo, int storedCount) {}
    private record Span(String prefix, String digits) {}

    private static BusinessException invalidConfig(String reason) {
        return new BusinessException(400, INVALID_CONFIG, "配置校验未通过：" + reason);
    }

    private static BusinessException invalidLocation() {
        return new BusinessException(400, INVALID_LOCATION, "请核对货架号和层号！");
    }

    private static String checkShelfNo(String shelfNo) {
        if (shelfNo == null || shelfNo.isEmpty() || shelfNo.length() > 20
                || !shelfNo.equals(shelfNo.strip()) || shelfNo.indexOf('-') >= 0) {
            throw invalidConfig("请核对货架号（1 至 20 个字符，无首尾空白和连字符）！");
        }
        return shelfNo;
    }

    private static int checkLayerNo(Integer layerNo) {
        if (layerNo == null || layerNo < 1 || layerNo > 32767) {
            throw invalidConfig("请核对层号（1 至 32767）！");
        }
        return layerNo;
    }

    private static Key key(ShelfKey input) {
        if (input == null) throw invalidConfig("请填写货架号和层号！");
        return new Key(checkShelfNo(input.getShelfNo()), checkLayerNo(input.getLayerNo()));
    }

    private static Key locationKey(ShelfRecountInput input) {
        if (input == null) throw invalidLocation();
        String shelfNo = input.getShelfNo();
        Integer layerNo = input.getLayerNo();
        if (shelfNo == null || shelfNo.isEmpty() || shelfNo.length() > 20
                || !shelfNo.equals(shelfNo.strip()) || shelfNo.indexOf('-') >= 0) {
            throw invalidLocation();
        }
        if (layerNo == null || layerNo < 1 || layerNo > 32767) throw invalidLocation();
        return new Key(shelfNo, layerNo);
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /** 取末尾连续数字前的部分作前缀；没有末尾数字时返回 null。 */
    private static Span trySpan(String shelfNo) {
        int i = shelfNo.length();
        while (i > 0 && isAsciiDigit(shelfNo.charAt(i - 1))) i--;
        if (i == shelfNo.length()) return null;
        return new Span(shelfNo.substring(0, i), shelfNo.substring(i));
    }

    private Span checkedSpan(String shelfNo) {
        checkShelfNo(shelfNo);
        Span span = trySpan(shelfNo);
        if (span == null) throw invalidConfig("范围货架号须以数字结尾！");
        return span;
    }

    ShelfLocationsGet200Response list(String shelfNo, Integer layerNo, String fromShelf, String toShelf) {
        String exactShelf = shelfNo == null ? null : checkShelfNo(shelfNo);
        Integer exactLayer = layerNo == null ? null : checkLayerNo(layerNo);
        Span from = null;
        Span to = null;
        if ((fromShelf == null) != (toShelf == null)) {
            throw invalidConfig("范围起止货架号须同时填写！");
        }
        if (fromShelf != null) {
            from = checkedSpan(fromShelf);
            to = checkedSpan(toShelf);
            if (!from.prefix().equals(to.prefix()) || from.digits().length() != to.digits().length()
                    || from.digits().compareTo(to.digits()) > 0) {
                throw invalidConfig("货架号范围无效：须同前缀、等宽数字且起号不大于止号！");
            }
        }
        var rows = db.query("SELECT shelf_no,layer_no,stored_count FROM shelf_location ORDER BY shelf_no,layer_no",
                (rs, i) -> new Row(rs.getString("shelf_no"), rs.getInt("layer_no"), rs.getInt("stored_count")));
        List<ShelfLocation> items = new ArrayList<>();
        Set<String> shelves = new HashSet<>();
        int storedTotal = 0;
        for (Row row : rows) {
            if (exactShelf != null && !exactShelf.equals(row.shelfNo())) continue;
            if (exactLayer != null && exactLayer != row.layerNo()) continue;
            if (from != null) {
                Span span = trySpan(row.shelfNo());
                if (span == null || !from.prefix().equals(span.prefix())
                        || from.digits().length() != span.digits().length()
                        || span.digits().compareTo(from.digits()) < 0
                        || span.digits().compareTo(to.digits()) > 0) {
                    continue;
                }
            }
            items.add(new ShelfLocation().shelfNo(row.shelfNo()).layerNo(row.layerNo()).storedCount(row.storedCount()));
            shelves.add(row.shelfNo());
            storedTotal += row.storedCount();
        }
        return new ShelfLocationsGet200Response(items, shelves.size(), items.size(), storedTotal);
    }

    ShelfLocation create(ShelfKey input) {
        Key key = key(input);
        try {
            db.update("INSERT INTO shelf_location(shelf_no,layer_no,stored_count) VALUES (?,?,0)",
                    key.shelfNo(), key.layerNo());
            return new ShelfLocation().shelfNo(key.shelfNo()).layerNo(key.layerNo()).storedCount(0);
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(409, SHELF_EXISTS, "库位已存在");
        } catch (DataAccessException ex) {
            throw new BusinessException(500, SAVE_FAILED, "提交失败，请重试！");
        }
    }

    ShelfLocationsInventoryPost200Response inventory(ShelfLocationsInventoryPostRequest input) {
        if (input == null) throw invalidConfig("请填写货架号、层号和实盘件数！");
        Key key = new Key(checkShelfNo(input.getShelfNo()), checkLayerNo(input.getLayerNo()));
        Integer actual = input.getActualCount();
        if (actual == null || actual < 0) throw invalidConfig("实盘件数须为非负整数！");
        var found = db.query("""
                SELECT s.stored_count,
                       (SELECT count(*) FROM parcel p
                         WHERE p.shelf_no=s.shelf_no AND p.layer_no=s.layer_no AND p.is_occupying) AS occupying_count
                  FROM shelf_location s WHERE s.shelf_no=? AND s.layer_no=?
                """, (rs, i) -> new int[]{rs.getInt("stored_count"), rs.getInt("occupying_count")},
                key.shelfNo(), key.layerNo());
        if (found.isEmpty()) throw new BusinessException(404, SHELF_NOT_FOUND, "库位不存在");
        int stored = found.getFirst()[0];
        int occupying = found.getFirst()[1];
        boolean matched = stored == occupying && occupying == actual;
        return new ShelfLocationsInventoryPost200Response(stored, occupying, actual, matched);
    }

    ShelfRecountResult recount(ShelfRecountInput input, String operator) {
        Key key = locationKey(input);
        try {
            ShelfRecountResult result = tx.execute(status -> {
                List<Integer> found = db.query("SELECT stored_count FROM shelf_location WHERE shelf_no=? AND layer_no=? FOR UPDATE",
                        (rs, i) -> rs.getInt(1), key.shelfNo(), key.layerNo());
                if (found.isEmpty()) throw new BusinessException(404, SHELF_NOT_FOUND, "库位不存在");
                int previous = found.getFirst();
                int stored = db.queryForObject("""
                        SELECT (SELECT count(*) FROM parcel p
                                 WHERE p.shelf_no=s.shelf_no AND p.layer_no=s.layer_no AND p.is_occupying)
                          FROM shelf_location s WHERE s.shelf_no=? AND s.layer_no=?
                        """, Integer.class, key.shelfNo(), key.layerNo());
                db.update("UPDATE shelf_location SET stored_count=? WHERE shelf_no=? AND layer_no=?",
                        stored, key.shelfNo(), key.layerNo());
                return new ShelfRecountResult(previous, stored, operator);
            });
            log.info("重算库位存量 time={} operId={} shelfNo={} layerNo={} previousCount={} storedCount={}",
                    LocalDateTime.now(clock), operator, key.shelfNo(), key.layerNo(),
                    result.getPreviousCount(), result.getStoredCount());
            return result;
        } catch (BusinessException ex) {
            throw ex;
        } catch (DataAccessException | TransactionException ex) {
            throw new BusinessException(500, RECOUNT_FAILED, "存量重算失败，请重试！");
        }
    }

    ShelfLocation renumber(ShelfLocationsRenumberPostRequest input) {
        if (input == null) throw invalidConfig("请填写原库位和目标库位！");
        Key original = key(input.getOriginal());
        Key target = key(input.getTarget());
        try {
            return tx.execute(status -> {
                Integer stored = firstInt("SELECT stored_count FROM shelf_location WHERE shelf_no=? AND layer_no=? FOR UPDATE",
                        original.shelfNo(), original.layerNo());
                if (stored == null) throw new BusinessException(404, SHELF_NOT_FOUND, "库位不存在");
                if (original.equals(target)) throw new BusinessException(409, UNCHANGED, "请选择不同的货架号或层号！");
                if (inStock(original)) throw new BusinessException(409, IN_STOCK_RENUMBER, "该库位仍有在库包裹，无法改号！");
                if (stored != 0) throw new BusinessException(409, COUNT_NONZERO, "库位存量不为零，请先盘点！");
                if (referenced(original)) throw new BusinessException(409, HISTORY_EXISTS, "该库位有历史包裹记录，无法改号或删除！");
                if (exists(target)) throw new BusinessException(409, SHELF_EXISTS, "库位已存在");
                db.update("UPDATE shelf_location SET shelf_no=?,layer_no=? WHERE shelf_no=? AND layer_no=?",
                        target.shelfNo(), target.layerNo(), original.shelfNo(), original.layerNo());
                return new ShelfLocation().shelfNo(target.shelfNo()).layerNo(target.layerNo()).storedCount(0);
            });
        } catch (BusinessException ex) {
            throw ex;
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(409, SHELF_EXISTS, "库位已存在");
        } catch (DataAccessException | TransactionException ex) {
            throw new BusinessException(500, SAVE_FAILED, "提交失败，请重试！");
        }
    }

    ShelfKey remove(ShelfKey input) {
        Key key = key(input);
        try {
            return tx.execute(status -> {
                Integer stored = firstInt("SELECT stored_count FROM shelf_location WHERE shelf_no=? AND layer_no=? FOR UPDATE",
                        key.shelfNo(), key.layerNo());
                if (stored == null) throw new BusinessException(404, SHELF_NOT_FOUND, "库位不存在");
                if (inStock(key)) throw new BusinessException(409, IN_STOCK_DELETE, "该库位仍有在库包裹，无法删除！");
                if (stored != 0) throw new BusinessException(409, COUNT_NONZERO, "库位存量不为零，请先盘点！");
                if (referenced(key)) throw new BusinessException(409, HISTORY_EXISTS, "该库位有历史包裹记录，无法改号或删除！");
                db.update("DELETE FROM shelf_location WHERE shelf_no=? AND layer_no=?", key.shelfNo(), key.layerNo());
                return new ShelfKey().shelfNo(key.shelfNo()).layerNo(key.layerNo());
            });
        } catch (BusinessException ex) {
            throw ex;
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException(409, HISTORY_EXISTS, "该库位有历史包裹记录，无法改号或删除！");
        } catch (DataAccessException | TransactionException ex) {
            throw new BusinessException(500, SAVE_FAILED, "提交失败，请重试！");
        }
    }

    private Integer firstInt(String sql, Object... args) {
        List<Integer> rows = db.query(sql, (rs, i) -> rs.getInt(1), args);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private boolean exists(Key key) {
        Integer one = firstInt("SELECT 1 FROM shelf_location WHERE shelf_no=? AND layer_no=?",
                key.shelfNo(), key.layerNo());
        return one != null;
    }

    /** 在库包裹（含已登记未上架）仍占用该层。 */
    private boolean inStock(Key key) {
        Integer one = firstInt("SELECT 1 FROM parcel WHERE shelf_no=? AND layer_no=? AND parcel_status=0 LIMIT 1",
                key.shelfNo(), key.layerNo());
        return one != null;
    }

    /** 仍引用该层的包裹，含已出库或已退回的历史记录。 */
    private boolean referenced(Key key) {
        Integer one = firstInt("SELECT 1 FROM parcel WHERE shelf_no=? AND layer_no=? LIMIT 1",
                key.shelfNo(), key.layerNo());
        return one != null;
    }
}
