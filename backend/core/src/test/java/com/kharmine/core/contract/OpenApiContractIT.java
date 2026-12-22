package com.kharmine.core.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.core.support.ApiIntegrationTest;
import java.nio.file.Files;
import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * API 계약: 코드 = `docs/openapi.yaml` = REST_API 문서의 표. 실제 응답 검증은 {@link ApiContract}.
 * 엔드포인트나 record를 바꿨으면 {@code OPENAPI_WRITE=1 ./gradlew :core:test --tests '*OpenApiContractIT'}로 다시 만든다.
 */
class OpenApiContractIT extends ApiIntegrationTest {

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mapping;

    @Test
    @DisplayName("REST_API 문서의 표와 구현된 엔드포인트가 정확히 같다")
    void implementedEndpointsMatchTheSpecification() {
        assertThat(new TreeSet<>(OpenApiGenerator.endpoints(mapping).keySet()))
                .isEqualTo(new TreeSet<>(RestApiSpec.read().keySet()));
    }

    @Test
    @DisplayName("docs/openapi.yaml이 코드와 같다")
    void documentMatchesTheCode() throws Exception {
        Map<String, Object> generated = new OpenApiGenerator().generate(mapping, RestApiSpec.read());
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setAllowUnicode(true);
        options.setDereferenceAliases(true);
        options.setWidth(1000);
        options.setSplitLines(false);
        String yaml = "# 자동 생성 파일. 다시 만들기: OPENAPI_WRITE=1 ./gradlew :core:test --tests '*OpenApiContractIT'\n"
                + new Yaml(options).dump(generated);
        if ("1".equals(System.getenv("OPENAPI_WRITE"))) {
            Files.writeString(ApiContract.FILE, yaml);
        }
        assertThat(ApiContract.load()).isEqualTo(new Yaml().load(yaml));
    }
}
