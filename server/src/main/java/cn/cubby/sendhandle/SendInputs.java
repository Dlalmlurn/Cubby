package cn.cubby.sendhandle;

import cn.cubby.api.model.SendCollect;
import cn.cubby.api.model.SendInspection;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.io.IOException;
import org.springframework.boot.jackson.JsonComponent;

// 仅处理 E 的两类现场输入。避免 Jackson 将小数截成核验结论、将非零整数转成接收确认。
@JsonComponent
class SendInputs {
    static class Inspection extends JsonDeserializer<SendInspection> {
        @Override
        public SendInspection deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            JsonNode body = parser.readValueAsTree();
            var input = new SendInspection().identityResult(result(body.path("identityResult")));
            if (!Integer.valueOf(1).equals(input.getIdentityResult())) return input;
            input.inspectionResult(result(body.path("inspectionResult")));
            if (!Integer.valueOf(1).equals(input.getInspectionResult())) return input;
            return input.actualWeight(body.path("actualWeight").textValue()).actualFee(body.path("actualFee").textValue());
        }

        private Integer result(JsonNode value) {
            return value.isIntegralNumber() && value.canConvertToInt() ? value.intValue() : null;
        }
    }

    static class Collection extends JsonDeserializer<SendCollect> {
        @Override
        public SendCollect deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            JsonNode body = parser.readValueAsTree();
            return new SendCollect().carrierName(body.path("carrierName").textValue())
                    .waybillNo(body.path("waybillNo").textValue()).received(body.path("received").booleanValue());
        }
    }
}
