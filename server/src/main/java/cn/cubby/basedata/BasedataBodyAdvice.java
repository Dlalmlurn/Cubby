package cn.cubby.basedata;

import cn.cubby.api.model.*;
import cn.cubby.common.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Type;
import java.util.Map;
import java.util.Set;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

import static cn.cubby.common.ErrorCode.INVALID_CONFIG;

/** 拒绝向 G 模块请求体塞入契约之外的字段，例如手工提交库位存量。 */
@ControllerAdvice(assignableTypes = BasedataController.class)
class BasedataBodyAdvice extends RequestBodyAdviceAdapter {
    private static final Map<Class<?>, Set<String>> FIELDS = Map.of(
            ShelfKey.class, Set.of("shelfNo", "layerNo"),
            ShelfLocationsInventoryPostRequest.class, Set.of("shelfNo", "layerNo", "actualCount"),
            ShelfRecountInput.class, Set.of("shelfNo", "layerNo"),
            ShelfLocationsRenumberPostRequest.class, Set.of("original", "target"),
            TariffInput.class, Set.of("carrierName", "region", "itemType", "billingRule"),
            TariffsTariffIdPatchRequest.class, Set.of("enabled"));

    private static final Set<String> RULE_FIELDS = Set.of("mode", "price", "firstKg", "firstPrice", "stepKg", "stepPrice");
    private static final Set<String> SHELF_KEY_FIELDS = Set.of("shelfNo", "layerNo");

    private final ObjectMapper json;

    BasedataBodyAdvice(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public boolean supports(MethodParameter parameter, Type targetType,
                            Class<? extends HttpMessageConverter<?>> converterType) {
        return FIELDS.containsKey(parameter.getParameterType());
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage input, MethodParameter parameter, Type targetType,
                                           Class<? extends HttpMessageConverter<?>> converterType) throws IOException {
        byte[] bytes = input.getBody().readAllBytes();
        JsonNode node;
        try {
            node = json.readTree(bytes);
        } catch (IOException malformed) {
            node = null;
        }
        if (node != null && node.isObject()) {
            Set<String> allowed = FIELDS.get(parameter.getParameterType());
            var names = node.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                if (!allowed.contains(name)) {
                    String message = "storedCount".equals(name) || "stored_count".equals(name)
                            ? "配置校验未通过：库位存量不接受手工改值，请按占用记录盘点重算！"
                            : "配置校验未通过：请核对提交的字段！";
                    throw new BusinessException(400, INVALID_CONFIG, message);
                }
            }
            if (parameter.getParameterType() == ShelfLocationsRenumberPostRequest.class) {
                for (String side : new String[]{"original", "target"}) {
                    JsonNode nested = node.get(side);
                    if (nested == null || !nested.isObject()) continue;
                    var nestedFields = nested.fieldNames();
                    while (nestedFields.hasNext()) {
                        String name = nestedFields.next();
                        if (!SHELF_KEY_FIELDS.contains(name)) {
                            String message = "storedCount".equals(name) || "stored_count".equals(name)
                                    ? "配置校验未通过：库位存量不接受手工改值，请按占用记录盘点重算！"
                                    : "配置校验未通过：请核对提交的字段！";
                            throw new BusinessException(400, INVALID_CONFIG, message);
                        }
                    }
                }
            }
            if (parameter.getParameterType() == TariffInput.class && node.path("billingRule").isObject()) {
                var ruleFields = node.path("billingRule").fieldNames();
                while (ruleFields.hasNext()) {
                    if (!RULE_FIELDS.contains(ruleFields.next())) {
                        throw new BusinessException(400, INVALID_CONFIG, "配置校验未通过：请核对计费规则！");
                    }
                }
            }
        }
        HttpHeaders headers = input.getHeaders();
        return new HttpInputMessage() {
            @Override
            public HttpHeaders getHeaders() {
                return headers;
            }

            @Override
            public java.io.InputStream getBody() {
                return new ByteArrayInputStream(bytes);
            }
        };
    }
}
