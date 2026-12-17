package cn.cubby;

import cn.cubby.common.ErrorCode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import static org.assertj.core.api.Assertions.assertThat;

class ContractTest {
    @Test
    void errorCodesMatchAllContractResponses() throws IOException {
        var codes = new TreeSet<String>();
        collect(new Yaml().load(Files.readString(Path.of("../api/openapi.yaml"))), codes);
        assertThat(ErrorCode.values()).extracting(Enum::name).containsExactlyInAnyOrderElementsOf(codes);
    }

    private void collect(Object node, Set<String> codes) {
        if (node instanceof Map<?, ?> object) {
            if (object.get("code") instanceof Map<?, ?> code && code.get("enum") instanceof List<?> names) {
                names.forEach(name -> codes.add(name.toString()));
            }
            object.values().forEach(value -> collect(value, codes));
        } else if (node instanceof List<?> array) {
            array.forEach(value -> collect(value, codes));
        }
    }
}
