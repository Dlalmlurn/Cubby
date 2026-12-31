package cn.cubby;

import cn.cubby.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import static org.assertj.core.api.Assertions.assertThat;

class ContractTest {
    @Test @DisplayName("TC-B01-01 TC-F01-01 Bug #82 三类照片目录与容器用户及持久卷一致")
    void photoDirectories() throws IOException {
        var yaml = new Yaml();
        var mapper = new ObjectMapper();
        JsonNode compose = mapper.valueToTree(yaml.load(Files.readString(Path.of("../deploy/docker-compose.yml"))));
        JsonNode app = mapper.valueToTree(yaml.load(Files.readString(Path.of("src/main/resources/application.yaml"))));
        var server = compose.at("/services/server");
        String dockerfile = Files.readString(Path.of("Dockerfile"));
        assertThat(dockerfile).contains("USER 10001");
        record Storage(String module, String variable, String folder, String path) {}
        for (var storage : List.of(
                new Storage("inbound", "CUBBY_PHOTO_DIRECTORY", "inbound", "/app/photos"),
                new Storage("pickup", "CUBBY_PICKUP_PHOTO_DIRECTORY", "outbound", "/app/outbound-photos"),
                new Storage("exception", "CUBBY_EXCEPTION_PHOTO_DIRECTORY", "feedback", "/app/feedback-photos"))) {
            String volume = storage.folder() + "-photos";
            assertThat(app.at("/cubby/" + storage.module() + "/photo-directory").asText())
                    .isEqualTo("${" + storage.variable() + ":${user.home}/.cubby/" + storage.folder() + "}");
            assertThat(server.path("environment").path(storage.variable()).asText()).isEqualTo(storage.path());
            assertThat(compose.path("volumes").has(volume)).isTrue();
            assertThat(mapper.convertValue(server.path("volumes"), String[].class)).contains(volume + ":" + storage.path());
            assertThat(dockerfile).containsPattern("mkdir [^&\\n]*" + storage.path() + "(?=\\s)")
                    .containsPattern("chown 10001 [^&\\n]*" + storage.path() + "(?=\\s)");
        }
    }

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
