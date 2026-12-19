package cn.cubby.basedata;

import cn.cubby.api.model.*;
import cn.cubby.common.BusinessException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import static cn.cubby.common.ErrorCode.*;

/** G02 资费条目维护。 */
@Service
@EnableConfigurationProperties({TariffService.Inbound.class, TariffService.Send.class})
class TariffService {
    private static final List<String> ITEM_TYPES = List.of("文件", "衣物", "日用品", "数码", "食品", "其他");
    private static final String ALL = "全部";
    private static final String MONEY = "[0-9]{1,8}(\\.[0-9]{1,2})?";
    private static final String WEIGHT = "[0-9]{1,7}(\\.[0-9]{1,3})?";
    private static final Set<String> RULE_KEYS = Set.of("mode", "price", "firstKg", "firstPrice", "stepKg", "stepPrice");
    private static final BigDecimal MIN_PRICE = new BigDecimal("0.01");
    private static final BigDecimal MAX_PRICE = new BigDecimal("99999999.99");
    private static final BigDecimal MIN_WEIGHT = new BigDecimal("0.001");
    private static final BigDecimal MAX_WEIGHT = new BigDecimal("9999999.999");

    @ConfigurationProperties("cubby.inbound")
    record Inbound(List<String> carriers) {}

    @ConfigurationProperties("cubby.send")
    record Send(List<String> regions) {}

    private record Condition(String region, String itemType) {}

    private record Row(int tariffId, String carrierName, String applyCondition, String billingRule, boolean enabled) {}

    private record Validated(String carrierName, String region, String itemType, String applyCondition,
                             String billingRule, TariffInputBillingRule rule) {}

    private static final RowMapper<Row> ROW = (rs, i) -> new Row(
            rs.getInt("tariff_id"), rs.getString("carrier_name"), rs.getString("apply_condition"),
            rs.getString("billing_rule"), rs.getBoolean("is_enabled"));

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final Inbound inbound;
    private final Send send;

    TariffService(JdbcTemplate db, TransactionTemplate tx, ObjectMapper json, Inbound inbound, Send send) {
        this.db = db;
        this.tx = tx;
        this.json = json;
        this.inbound = inbound;
        this.send = send;
    }

    private static BusinessException invalidConfig(String reason) {
        return new BusinessException(400, INVALID_CONFIG, "配置校验未通过：" + reason);
    }

    private static void positiveId(Integer tariffId) {
        if (tariffId == null || tariffId <= 0) throw invalidConfig("请核对资费编号！");
    }

    List<ProvinceName> regions() {
        return send.regions().stream().map(ProvinceName::fromValue).toList();
    }

    TariffsGet200Response list(String carrierName, Boolean enabled) {
        if (carrierName != null && !inbound.carriers().contains(carrierName)) {
            throw invalidConfig("请核对快递公司！");
        }
        var sql = new StringBuilder("SELECT tariff_id,carrier_name,apply_condition,billing_rule,is_enabled FROM tariff_standard WHERE true");
        var args = new ArrayList<Object>();
        if (carrierName != null) {
            sql.append(" AND carrier_name=?");
            args.add(carrierName);
        }
        if (enabled != null) {
            sql.append(" AND is_enabled=?");
            args.add(enabled);
        }
        sql.append(" ORDER BY tariff_id DESC");
        var rows = db.query(sql.toString(), ROW, args.toArray());
        var items = rows.stream().map(this::version).toList();
        int enabledCount = (int) rows.stream().filter(Row::enabled).count();
        return new TariffsGet200Response(items, items.size(), enabledCount);
    }

    TariffVersion get(Integer tariffId) {
        positiveId(tariffId);
        Row row = find(tariffId);
        if (row == null) throw notFound();
        return version(row);
    }

    TariffVersion create(TariffInput input) {
        return write(() -> {
            lockTable();
            Validated value = validate(input);
            checkConflict(value.carrierName(), value.region(), value.itemType(), null);
            int id = insert(value);
            return new TariffVersion(id, true, InboundCarrier.fromValue(value.carrierName()),
                    TariffVersion.RegionEnum.fromValue(value.region()), value.itemType(), value.rule());
        });
    }

    TariffVersion replace(Integer tariffId, TariffInput input) {
        positiveId(tariffId);
        return write(() -> {
            lockTable();
            if (find(tariffId) == null) throw notFound();
            Validated value = validate(input);
            checkConflict(value.carrierName(), value.region(), value.itemType(), tariffId);
            int id = insert(value);
            db.update("UPDATE tariff_standard SET is_enabled=FALSE WHERE tariff_id=?", tariffId);
            return new TariffVersion(id, true, InboundCarrier.fromValue(value.carrierName()),
                    TariffVersion.RegionEnum.fromValue(value.region()), value.itemType(), value.rule());
        });
    }

    TariffVersion toggle(Integer tariffId, TariffsTariffIdPatchRequest input) {
        positiveId(tariffId);
        if (input == null || input.getEnabled() == null) throw invalidConfig("请选择启用状态！");
        boolean enabled = input.getEnabled();
        return write(() -> {
            lockTable();
            Row row = find(tariffId);
            if (row == null) throw notFound();
            if (row.enabled() == enabled) return version(row);
            if (enabled) {
                Validated value = validateStored(row);
                checkConflict(value.carrierName(), value.region(), value.itemType(), tariffId);
            }
            db.update("UPDATE tariff_standard SET is_enabled=? WHERE tariff_id=?", enabled, tariffId);
            return version(new Row(row.tariffId(), row.carrierName(), row.applyCondition(), row.billingRule(), enabled));
        });
    }

    TariffsTariffIdDelete200Response delete(Integer tariffId) {
        positiveId(tariffId);
        try {
            return tx.execute(status -> {
                lockTable();
                if (find(tariffId) == null) throw notFound();
                Integer used = firstInt("SELECT 1 FROM send_order WHERE tariff_id=? LIMIT 1", tariffId);
                if (used != null) throw referenced();
                db.update("DELETE FROM tariff_standard WHERE tariff_id=?", tariffId);
                return new TariffsTariffIdDelete200Response(tariffId);
            });
        } catch (BusinessException ex) {
            throw ex;
        } catch (DataIntegrityViolationException ex) {
            throw referenced();
        } catch (DataAccessException | TransactionException ex) {
            throw new BusinessException(500, SAVE_FAILED, "提交失败，请重试！");
        }
    }

    private <T> T write(java.util.function.Supplier<T> action) {
        try {
            return tx.execute(status -> action.get());
        } catch (BusinessException ex) {
            throw ex;
        } catch (DataAccessException | TransactionException ex) {
            throw new BusinessException(500, SAVE_FAILED, "提交失败，请重试！");
        }
    }

    private static BusinessException notFound() {
        return new BusinessException(404, TARIFF_NOT_FOUND, "资费条目不存在");
    }

    private static BusinessException referenced() {
        return new BusinessException(409, TARIFF_REFERENCED, "该资费已有订单引用，无法删除，可另行停用！");
    }

    private void lockTable() {
        db.execute("LOCK TABLE tariff_standard IN SHARE ROW EXCLUSIVE MODE");
    }

    private Row find(int tariffId) {
        var rows = db.query("SELECT tariff_id,carrier_name,apply_condition,billing_rule,is_enabled FROM tariff_standard WHERE tariff_id=?",
                ROW, tariffId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private Integer firstInt(String sql, Object... args) {
        var rows = db.query(sql, (rs, i) -> rs.getInt(1), args);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private int insert(Validated value) {
        return db.queryForObject("""
                INSERT INTO tariff_standard(carrier_name,apply_condition,billing_rule,is_enabled)
                VALUES (?,?,?,TRUE) RETURNING tariff_id
                """, Integer.class, value.carrierName(), value.applyCondition(), value.billingRule());
    }

    private TariffVersion version(Row row) {
        Condition condition = parseCondition(row.applyCondition());
        if (condition == null) throw invalidConfig("请修正资费 " + row.tariffId() + " 的适用范围！");
        TariffInputBillingRule rule = parseRule(row.billingRule());
        if (rule == null) throw invalidConfig("请修正资费 " + row.tariffId() + " 的计费规则！");
        try {
            return new TariffVersion(row.tariffId(), row.enabled(), InboundCarrier.fromValue(row.carrierName()),
                    TariffVersion.RegionEnum.fromValue(condition.region()), condition.itemType(), rule);
        } catch (IllegalArgumentException ex) {
            throw invalidConfig("请修正资费 " + row.tariffId() + " 的适用范围或计费规则！");
        }
    }

    private Validated validate(TariffInput input) {
        if (input == null) throw invalidConfig("请填写资费内容！");
        String carrier = input.getCarrierName();
        if (carrier == null || !inbound.carriers().contains(carrier)) throw invalidConfig("请核对快递公司！");
        String rawRegion = input.getRegion();
        String region = rawRegion == null ? null : rawRegion.strip();
        if (region == null || region.isEmpty() || !(ALL.equals(region) || send.regions().contains(region))) {
            throw invalidConfig("请核对目的地区（须为配置中的省级行政区全称或“全部”）！");
        }
        String itemType = input.getItemType();
        if (itemType == null || !(ALL.equals(itemType) || ITEM_TYPES.contains(itemType))) {
            throw invalidConfig("请核对物品类型！");
        }
        TariffInputBillingRule billing = input.getBillingRule();
        if (billing == null) throw invalidConfig("请填写计费规则！");
        String mode = billing.getMode();
        TariffInputBillingRule rule;
        String ruleText;
        if ("FIXED".equals(mode)) {
            if (notBlank(billing.getFirstKg()) || notBlank(billing.getFirstPrice())
                    || notBlank(billing.getStepKg()) || notBlank(billing.getStepPrice())) {
                throw invalidConfig("固定价不应填写首重或续重参数！");
            }
            String price = money(billing.getPrice(), false, "固定价");
            rule = new TariffInputBillingRule().mode("FIXED").price(price);
            ruleText = writeJson(map("mode", "FIXED", "price", price));
        } else if ("STEP".equals(mode)) {
            if (notBlank(billing.getPrice())) throw invalidConfig("首续重不应填写固定价！");
            String firstKg = weight(billing.getFirstKg(), "首重");
            String firstPrice = money(billing.getFirstPrice(), false, "首重价");
            String stepKg = weight(billing.getStepKg(), "续重单位");
            String stepPrice = money(billing.getStepPrice(), true, "续重价");
            rule = new TariffInputBillingRule().mode("STEP").firstKg(firstKg).firstPrice(firstPrice)
                    .stepKg(stepKg).stepPrice(stepPrice);
            ruleText = writeJson(map("mode", "STEP", "firstKg", firstKg, "firstPrice", firstPrice,
                    "stepKg", stepKg, "stepPrice", stepPrice));
        } else {
            throw invalidConfig("请选择计费方式（固定价或首续重）！");
        }
        String conditionText = writeJson(map("region", region, "itemType", itemType));
        if (conditionText.length() > 500 || ruleText.length() > 1000) {
            throw invalidConfig("资费配置内容超出长度上限！");
        }
        return new Validated(carrier, region, itemType, conditionText, ruleText, rule);
    }

    private Validated validateStored(Row row) {
        Condition condition = parseCondition(row.applyCondition());
        TariffInputBillingRule rule = parseRule(row.billingRule());
        if (condition == null) throw invalidConfig("请修正该条目的适用范围！");
        if (rule == null) throw invalidConfig("请修正该条目的计费规则！");
        TariffInput input = new TariffInput().carrierName(row.carrierName()).region(condition.region())
                .itemType(condition.itemType()).billingRule(rule);
        return validate(input);
    }

    private void checkConflict(String carrier, String region, String itemType, Integer excludeId) {
        var sql = new StringBuilder("SELECT tariff_id,apply_condition FROM tariff_standard WHERE is_enabled AND carrier_name=?");
        var args = new ArrayList<Object>();
        args.add(carrier);
        if (excludeId != null) {
            sql.append(" AND tariff_id<>?");
            args.add(excludeId);
        }
        var rows = db.query(sql.toString(), (rs, i) -> new Row(rs.getInt("tariff_id"), null, rs.getString("apply_condition"),
                null, true), args.toArray());
        for (Row other : rows) {
            Condition condition = parseCondition(other.applyCondition());
            if (condition == null) {
                throw new BusinessException(409, TARIFF_CONFLICT,
                        "已启用资费 " + other.tariffId() + " 的适用范围无法解析，请修正该条目！");
            }
            boolean sameRegion = ALL.equals(region) || ALL.equals(condition.region()) || region.equals(condition.region());
            boolean sameItem = ALL.equals(itemType) || ALL.equals(condition.itemType()) || itemType.equals(condition.itemType());
            if (sameRegion && sameItem) {
                throw new BusinessException(409, TARIFF_CONFLICT,
                        "与已启用资费 " + other.tariffId() + " 的适用范围冲突！");
            }
        }
    }

    private String money(String text, boolean allowZero, String label) {
        if (text == null || !text.matches(MONEY)) {
            throw invalidConfig(label + "须为最多两位小数的金额！");
        }
        var value = new BigDecimal(text);
        var min = allowZero ? BigDecimal.ZERO : MIN_PRICE;
        if (value.compareTo(min) < 0 || value.compareTo(MAX_PRICE) > 0) {
            throw invalidConfig(label + "须在 " + (allowZero ? "0.00" : "0.01") + " 至 99999999.99 元之间！");
        }
        return value.setScale(2).toPlainString();
    }

    private String weight(String text, String label) {
        if (text == null || !text.matches(WEIGHT)) {
            throw invalidConfig(label + "须为最多三位小数的重量！");
        }
        var value = new BigDecimal(text);
        if (value.compareTo(MIN_WEIGHT) < 0 || value.compareTo(MAX_WEIGHT) > 0) {
            throw invalidConfig(label + "须在 0.001 至 9999999.999 千克之间！");
        }
        return value.setScale(3).toPlainString();
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private Condition parseCondition(String text) {
        try {
            JsonNode node = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(text);
            if (node == null || !node.isObject()) return null;
            JsonNode region = node.get("region");
            JsonNode item = node.get("itemType");
            if (region == null || item == null || !region.isTextual() || !item.isTextual()) return null;
            return new Condition(region.asText(), item.asText());
        } catch (Exception ex) {
            return null;
        }
    }

    private TariffInputBillingRule parseRule(String text) {
        try {
            if (text == null) return null;
            JsonNode node = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(text);
            if (node == null || !node.isObject()) return null;
            var fields = node.fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                if (!RULE_KEYS.contains(entry.getKey()) || !entry.getValue().isTextual()) return null;
            }
            var rule = new TariffInputBillingRule();
            if (node.has("mode")) rule.setMode(node.get("mode").asText());
            if (node.has("price")) rule.setPrice(node.get("price").asText());
            if (node.has("firstKg")) rule.setFirstKg(node.get("firstKg").asText());
            if (node.has("firstPrice")) rule.setFirstPrice(node.get("firstPrice").asText());
            if (node.has("stepKg")) rule.setStepKg(node.get("stepKg").asText());
            if (node.has("stepPrice")) rule.setStepPrice(node.get("stepPrice").asText());
            return rule;
        } catch (Exception ex) {
            return null;
        }
    }

    private Map<String, String> map(String... pairs) {
        var result = new LinkedHashMap<String, String>();
        for (int i = 0; i + 1 < pairs.length; i += 2) result.put(pairs[i], pairs[i + 1]);
        return result;
    }

    private String writeJson(Map<String, String> value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
