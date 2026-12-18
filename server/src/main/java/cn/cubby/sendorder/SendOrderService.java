package cn.cubby.sendorder;

import cn.cubby.api.model.*;
import cn.cubby.common.BusinessException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import static cn.cubby.common.ErrorCode.*;

/** D01 匹配资费与预估运费、D02 寄件下单与寄件码生成、D03 地址联想与本人订单查询。 */
@Service
@EnableConfigurationProperties({SendOrderService.Settings.class, SendOrderService.Inbound.class})
class SendOrderService {
    static final List<String> ITEM_TYPES = List.of("文件", "衣物", "日用品", "数码", "食品", "其他");
    private static final String ALL = "全部";
    private static final String MONEY = "[0-9]{1,8}(\\.[0-9]{1,2})?";
    private static final String WEIGHT = "[0-9]{1,7}(\\.[0-9]{1,3})?";
    private static final BigDecimal MIN_MONEY = new BigDecimal("0.01");
    private static final BigDecimal MAX_MONEY = new BigDecimal("99999999.99");
    private static final BigDecimal MIN_WEIGHT = new BigDecimal("0.001");
    private static final BigDecimal MAX_WEIGHT = new BigDecimal("9999999.999");

    @ConfigurationProperties("cubby.send")
    record Settings(int arrivalLimitHours, List<String> regions) {
        Settings {
            if (arrivalLimitHours <= 0) throw new IllegalArgumentException("到站时限须为正整数");
        }
    }

    @ConfigurationProperties("cubby.inbound")
    record Inbound(List<String> carriers) {}

    private record Condition(String region, String itemType) {}

    private record TariffRow(int tariffId, String applyCondition, String billingRule) {}

    record QuoteResult(Integer tariffId, String estimatedFee) {
        static final QuoteResult NONE = new QuoteResult(null, null);
    }

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ObjectMapper json;
    private final Settings settings;
    private final Inbound inbound;
    private final SendCodeGenerator codes;

    SendOrderService(JdbcTemplate db, TransactionTemplate tx, Clock clock, ObjectMapper json,
                     Settings settings, Inbound inbound, SendCodeGenerator codes) {
        this.db = db;
        this.tx = tx;
        this.clock = clock;
        this.json = json;
        this.settings = settings;
        this.inbound = inbound;
        this.codes = codes;
    }

    private static BusinessException incomplete() {
        return new BusinessException(400, INCOMPLETE_RECEIVER, "请完整填写收件人信息及物品类型！");
    }

    private static BusinessException invalidSelection() {
        return new BusinessException(400, INVALID_SELECTION, "请从列表选择物品类型和快递公司！");
    }

    private static BusinessException invalidWeight() {
        return new BusinessException(400, INVALID_WEIGHT, "请填写大于零且最多三位小数的重量！");
    }

    private static BusinessException invalidQuery() {
        return new BusinessException(400, INVALID_QUERY, "请核对筛选条件和分页参数！");
    }

    SendQuote quote(SendQuoteRequest input) {
        if (input == null) throw incomplete();
        String itemType = input.getItemType();
        if (itemType == null || itemType.isBlank()) throw incomplete();
        String carrier = input.getCarrierName();
        if (!ITEM_TYPES.contains(itemType) || carrier == null || !inbound.carriers().contains(carrier)) {
            throw invalidSelection();
        }
        String region = input.getRegion() == null ? null : input.getRegion().strip();
        if (region == null || region.isEmpty() || ALL.equals(region) || !settings.regions().contains(region)) {
            throw new BusinessException(400, INVALID_REGION, "请先选择收件地区！");
        }
        BigDecimal weight = input.getEstimatedWeight() == null ? null : weight(input.getEstimatedWeight());
        QuoteResult result = price(carrier, itemType, region, weight, false);
        return new SendQuote(result.estimatedFee(), result.tariffId());
    }

    SendOrder create(SendRequest input, String userId) {
        if (firstInt("SELECT 1 FROM user_account WHERE user_id=?", userId) == null) {
            throw new BusinessException(401, UNAUTHORIZED, "请重新登录！");
        }
        if (input == null) throw incomplete();

        String itemType = input.getItemType();
        String receiverName = text(input.getReceiverName());
        String receiverMobileRaw = input.getReceiverMobile();
        String senderName = text(input.getSenderName());
        String senderMobileRaw = input.getSenderMobile();

        // 先查收件姓名、收件手机号和物品类型是否缺失，再查寄件资料缺项和双方姓名长度。
        if (receiverName == null || receiverName.isEmpty() || receiverMobileRaw == null || receiverMobileRaw.isBlank()
                || itemType == null || itemType.isBlank()) {
            throw incomplete();
        }
        if (senderName == null || senderName.isEmpty() || senderMobileRaw == null || senderMobileRaw.isBlank()
                || receiverName.codePointCount(0, receiverName.length()) > 50
                || senderName.codePointCount(0, senderName.length()) > 50) {
            throw new BusinessException(400, INVALID_CONTACT, "请核对寄件资料和双方姓名长度！");
        }

        // 收件地区与详细地址直接拼接，不加分隔符，合计不超过 300 字符。
        String region = input.getRegion() == null ? null : input.getRegion().strip();
        String detail = text(input.getDetailAddress());
        if (region == null || region.isEmpty() || ALL.equals(region) || !settings.regions().contains(region)
                || detail == null || detail.isEmpty()) {
            throw new BusinessException(400, INVALID_ADDRESS, "收件地址格式不正确，请检查后提交！");
        }
        String address = region + detail;
        if (address.codePointCount(0, address.length()) > 300) {
            throw new BusinessException(400, INVALID_ADDRESS, "收件地址格式不正确，请检查后提交！");
        }

        String senderMobile = mobile(senderMobileRaw);
        String receiverMobile = mobile(receiverMobileRaw);

        if (!ITEM_TYPES.contains(itemType) || input.getCarrierName() == null
                || !inbound.carriers().contains(input.getCarrierName())) {
            throw invalidSelection();
        }
        String carrier = input.getCarrierName();
        BigDecimal weight = input.getEstimatedWeight() == null ? null : weight(input.getEstimatedWeight());

        try {
            return tx.execute(status -> {
                QuoteResult quote = price(carrier, itemType, region, weight, true);
                LocalDateTime orderTime = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
                int limitHours = settings.arrivalLimitHours();
                LocalDateTime deadline = orderTime.plusHours(limitHours);
                for (int attempt = 0; attempt < 3; attempt++) {
                    String sendCode = codes.next();
                    var ids = db.query("""
                            INSERT INTO send_order(sender_id,carrier_name,tariff_id,item_type,sender_name,sender_mobile,
                                receiver_name,receiver_mobile,receiver_address,estimated_fee,send_code,order_status,
                                order_time,arrival_limit_hours,arrival_deadline)
                            VALUES (?,?,?,?,?,?,?,?,?,?,?,0,?,?,?)
                            ON CONFLICT (send_code) DO NOTHING RETURNING order_id
                            """, (rs, i) -> rs.getString(1), userId, carrier, quote.tariffId(), itemType, senderName,
                            senderMobile, receiverName, receiverMobile, address,
                            quote.estimatedFee() == null ? null : new BigDecimal(quote.estimatedFee()),
                            sendCode, orderTime, limitHours, deadline);
                    if (!ids.isEmpty()) {
                        SendOrder saved = findOwn(ids.getFirst(), userId);
                        if (saved == null) throw new IllegalStateException("新订单读取失败");
                        return saved;
                    }
                }
                throw new BusinessException(500, ORDER_CREATE_FAILED, "下单失败，请重试！");
            });
        } catch (BusinessException ex) {
            throw ex;
        } catch (DataAccessException | TransactionException ex) {
            throw new BusinessException(500, ORDER_CREATE_FAILED, "下单失败，请重试！");
        }
    }

    SendPage list(Integer status, Integer page, Integer pageSize, String userId) {
        if (status != null && (status < 0 || status > 4)) throw invalidQuery();
        int currentPage = page == null ? 1 : page;
        int size = pageSize == null ? 20 : pageSize;
        if (currentPage < 1 || size < 1 || size > 100) throw invalidQuery();
        var where = new StringBuilder(" FROM send_order WHERE sender_id=?");
        var args = new ArrayList<Object>();
        args.add(userId);
        if (status != null) {
            where.append(" AND order_status=?");
            args.add(status);
        }
        Integer total = db.queryForObject("SELECT count(*)" + where, Integer.class, args.toArray());
        var pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) (currentPage - 1) * size);
        var items = db.query("SELECT *" + where + " ORDER BY order_time DESC, order_id DESC LIMIT ? OFFSET ?",
                this::mapOrder, pageArgs.toArray());
        return new SendPage(total == null ? 0 : total, currentPage, size, items);
    }

    SendOrder detail(String orderId, String userId) {
        SendOrder order = orderId == null || orderId.isEmpty() ? null : findOwn(orderId, userId);
        if (order == null) throw new BusinessException(404, ORDER_INACCESSIBLE, "无法访问该订单！");
        return order;
    }

    List<SendAddress> addresses(String keyword, String userId) {
        var rows = db.query("""
                SELECT receiver_name,receiver_mobile,receiver_address FROM send_order
                WHERE sender_id=? ORDER BY order_time DESC, order_id DESC
                """, (rs, i) -> new SendAddress(rs.getString(1), rs.getString(2), rs.getString(3)), userId);
        String filter = keyword == null || keyword.isBlank() ? null : keyword;
        var seen = new LinkedHashSet<String>();
        var result = new ArrayList<SendAddress>();
        for (SendAddress address : rows) {
            if (filter != null && !address.getReceiverAddress().contains(filter)) continue;
            String key = address.getReceiverName() + "\0" + address.getReceiverMobile() + "\0" + address.getReceiverAddress();
            if (seen.add(key)) result.add(address);
        }
        return result;
    }

    SendStats statistics(LocalDate orderDate) {
        if (orderDate == null) throw invalidQuery();
        LocalDateTime from = orderDate.atStartOfDay();
        LocalDateTime until = orderDate.plusDays(1).atStartOfDay();
        var summary = db.query("""
                SELECT count(*), sum(estimated_fee), count(*) FILTER (WHERE estimated_fee IS NULL)
                FROM send_order WHERE order_time>=? AND order_time<?
                """, (rs, i) -> new Object[]{rs.getInt(1), rs.getBigDecimal(2), rs.getInt(3)}, from, until).getFirst();
        int orderCount = (Integer) summary[0];
        BigDecimal estimatedTotal = (BigDecimal) summary[1];
        int missingCount = (Integer) summary[2];
        var grouped = db.query("""
                SELECT item_type, count(*) FROM send_order
                WHERE order_time>=? AND order_time<?
                GROUP BY item_type
                """, (rs, i) -> Map.entry(rs.getString(1), rs.getInt(2)), from, until);
        Map<String, Integer> counts = new HashMap<>();
        grouped.forEach(entry -> counts.put(entry.getKey(), entry.getValue()));
        var byItem = new ArrayList<SendStatsByItemInner>();
        for (String item : ITEM_TYPES) {
            Integer count = counts.get(item);
            if (count != null && count > 0) {
                byItem.add(new SendStatsByItemInner(SendStatsByItemInner.ItemTypeEnum.fromValue(item), count));
            }
        }
        return new SendStats(orderCount, estimatedTotal == null ? null : estimatedTotal.setScale(2).toPlainString(),
                missingCount, byItem);
    }

    private QuoteResult price(String carrier, String itemType, String region, BigDecimal weight, boolean lock) {
        var rows = db.query("SELECT tariff_id,apply_condition,billing_rule FROM tariff_standard WHERE is_enabled AND carrier_name=?"
                + (lock ? " FOR SHARE" : ""), (rs, i) -> new TariffRow(rs.getInt(1), rs.getString(2), rs.getString(3)), carrier);
        boolean uncertain = false;
        var matched = new ArrayList<TariffRow>();
        for (TariffRow row : rows) {
            Condition condition = parseCondition(row.applyCondition());
            if (condition == null) {
                uncertain = true;
                continue;
            }
            boolean regionMatch = ALL.equals(condition.region()) || region.equals(condition.region());
            boolean itemMatch = ALL.equals(condition.itemType()) || itemType.equals(condition.itemType());
            if (regionMatch && itemMatch) matched.add(row);
        }
        if (uncertain || matched.size() != 1) return QuoteResult.NONE;
        TariffRow row = matched.getFirst();
        BigDecimal fee = fee(row.billingRule(), weight);
        if (fee == null || fee.compareTo(MIN_MONEY) < 0 || fee.compareTo(MAX_MONEY) > 0) return QuoteResult.NONE;
        return new QuoteResult(row.tariffId(), fee.setScale(2).toPlainString());
    }

    private BigDecimal fee(String billingRule, BigDecimal weight) {
        try {
            JsonNode rule = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(billingRule);
            if (rule == null || !rule.isObject()) return null;
            String mode = text(rule, "mode");
            if ("FIXED".equals(mode)) {
                return money(text(rule, "price"), false);
            }
            if ("STEP".equals(mode)) {
                BigDecimal firstKg = weightValue(text(rule, "firstKg"));
                BigDecimal firstPrice = money(text(rule, "firstPrice"), false);
                BigDecimal stepKg = weightValue(text(rule, "stepKg"));
                BigDecimal stepPrice = money(text(rule, "stepPrice"), true);
                if (firstKg == null || firstPrice == null || stepKg == null || stepPrice == null) return null;
                BigDecimal actual = weight == null ? firstKg : weight;
                if (actual.compareTo(firstKg) <= 0) return firstPrice;
                BigDecimal blocks = actual.subtract(firstKg).divide(stepKg, 0, RoundingMode.CEILING);
                return firstPrice.add(stepPrice.multiply(blocks));
            }
            return null;
        } catch (Exception ex) {
            return null;
        }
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

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    private static BigDecimal money(String text, boolean allowZero) {
        if (text == null || !text.matches(MONEY)) return null;
        var value = new BigDecimal(text);
        if (value.compareTo(allowZero ? BigDecimal.ZERO : MIN_MONEY) < 0 || value.compareTo(MAX_MONEY) > 0) return null;
        return value;
    }

    private static BigDecimal weightValue(String text) {
        if (text == null || !text.matches(WEIGHT)) return null;
        var value = new BigDecimal(text);
        if (value.compareTo(MIN_WEIGHT) < 0 || value.compareTo(MAX_WEIGHT) > 0) return null;
        return value;
    }

    private static BigDecimal weight(String text) {
        if (text == null || !text.matches(WEIGHT)) throw invalidWeight();
        var value = new BigDecimal(text);
        if (value.compareTo(MIN_WEIGHT) < 0 || value.compareTo(MAX_WEIGHT) > 0) throw invalidWeight();
        return value;
    }

    private static String mobile(String raw) {
        String value = raw.strip();
        if (value.startsWith("+86")) value = value.substring(3);
        if (!value.matches("[0-9]{11}")) {
            throw new BusinessException(400, INVALID_MOBILE, "请输入 11 位数字的手机号！");
        }
        if (!value.matches("1[3-9][0-9]{9}")) {
            throw new BusinessException(400, INVALID_PREFIX, "手机号段有误，请核对号码！");
        }
        return value;
    }

    private static String text(String value) {
        return value == null ? null : value.strip();
    }

    private Integer firstInt(String sql, Object... args) {
        var rows = db.query(sql, (rs, i) -> rs.getInt(1), args);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private SendOrder findOwn(String orderId, String userId) {
        var rows = db.query("SELECT * FROM send_order WHERE order_id=? AND sender_id=?", this::mapOrder, orderId, userId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private OffsetDateTime time(ResultSet rs, String field) throws SQLException {
        LocalDateTime local = rs.getObject(field, LocalDateTime.class);
        return local == null ? null : local.atZone(clock.getZone()).toOffsetDateTime();
    }

    private SendOrder mapOrder(ResultSet rs, int row) throws SQLException {
        var order = new SendOrder(rs.getString("order_id"), InboundCarrier.fromValue(rs.getString("carrier_name")),
                SendOrder.ItemTypeEnum.fromValue(rs.getString("item_type")), rs.getString("sender_name"),
                rs.getString("sender_mobile"), rs.getString("receiver_name"), rs.getString("receiver_mobile"),
                rs.getString("receiver_address"), rs.getString("send_code"),
                SendOrder.OrderStatusEnum.fromValue(rs.getInt("order_status")),
                time(rs, "order_time"), rs.getInt("arrival_limit_hours"), time(rs, "arrival_deadline"),
                rs.getString("estimated_fee"), rs.getObject("tariff_id", Integer.class));
        if (rs.getObject("identity_result") != null) {
            order.identityResult(SendOrder.IdentityResultEnum.fromValue(rs.getInt("identity_result")));
        }
        if (rs.getObject("inspection_result") != null) {
            order.inspectionResult(SendOrder.InspectionResultEnum.fromValue(rs.getInt("inspection_result")));
        }
        if (rs.getObject("cancel_reason") != null) {
            order.cancelReason(SendOrder.CancelReasonEnum.fromValue(rs.getInt("cancel_reason")));
        }
        return order.arrivalTime(time(rs, "arrival_time")).actualWeight(rs.getString("actual_weight"))
                .actualFee(rs.getString("actual_fee")).payTime(time(rs, "pay_time"))
                .waybillNo(rs.getString("waybill_no")).collectTime(time(rs, "collect_time"));
    }
}
