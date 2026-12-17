package cn.cubby.sendhandle;

import cn.cubby.common.BusinessException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;

import static cn.cubby.common.ErrorCode.INVALID_CHARGE;

record Charge(BigDecimal weight, BigDecimal fee) {
    private static final String KG = "[0-9]{1,7}(\\.[0-9]{1,3})?";
    private static final String YUAN = "[0-9]{1,8}(\\.[0-9]{1,2})?";

    static BusinessException invalid() {
        return new BusinessException(400, INVALID_CHARGE, "请核对实际重量和运费！");
    }

    static Charge parse(String weight, String fee) {
        return new Charge(decimal(weight, KG, false), decimal(fee, YUAN, false));
    }

    private static BigDecimal decimal(String text, String pattern, boolean allowZero) {
        if (text == null || !text.matches(pattern)) throw invalid();
        var value = new BigDecimal(text);
        if (!allowZero && value.signum() == 0) throw invalid();
        return value;
    }

    void verify(ObjectMapper json, String rule) {
        try {
            JsonNode data = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(rule);
            BigDecimal expected = switch (data.path("mode").asText()) {
                case "FIXED" -> decimal(data.path("price").textValue(), YUAN, false);
                case "STEP" -> {
                    var first = decimal(data.path("firstKg").textValue(), KG, false);
                    var price = decimal(data.path("firstPrice").textValue(), YUAN, false);
                    var step = decimal(data.path("stepKg").textValue(), KG, false);
                    var extra = decimal(data.path("stepPrice").textValue(), YUAN, true);
                    var count = weight.subtract(first).max(BigDecimal.ZERO).divide(step, 0, RoundingMode.CEILING);
                    yield price.add(extra.multiply(count));
                }
                default -> throw invalid();
            };
            if (fee.compareTo(expected) != 0) throw invalid();
        } catch (JsonProcessingException ex) {
            throw invalid();
        }
    }
}
