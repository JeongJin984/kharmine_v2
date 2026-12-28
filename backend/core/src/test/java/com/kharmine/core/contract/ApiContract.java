package com.kharmine.core.contract;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;

/**
 * 실제 응답이 `docs/openapi.yaml`과 맞는지 본다. {@code ApiClient}가 모든 응답에 대해 부르므로
 * 인수 테스트 전체가 계약 테스트를 겸한다. 문서에 없는 필드·상태, 빠진 필드, 다른 타입이면 실패한다.
 */
public final class ApiContract {

    static final Path FILE = RestApiSpec.repositoryRoot().resolve("docs/openapi.yaml");

    private record Operation(String key, Pattern path, long literals, Map<String, Object> definition) {
    }

    private static final class Loaded {
        static final Map<String, Object> DOCUMENT = load();
        static final List<Operation> OPERATIONS = operations(DOCUMENT);
    }

    private ApiContract() {
    }

    static Map<String, Object> load() {
        try {
            return new Yaml().load(Files.readString(FILE));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void verify(String method, String pathWithQuery, int status, JsonNode body) {
        String path = pathWithQuery.replaceAll("\\?.*", "");
        // 고정 경로(/portfolios/x/plans/previews)가 변수 경로보다 먼저다.
        Operation operation = Loaded.OPERATIONS.stream()
                .filter(candidate -> candidate.key().startsWith(method + " ") && candidate.path().matcher(path).matches())
                .max(java.util.Comparator.comparingLong(Operation::literals))
                .orElse(null);
        String where = method + " " + path + " → " + status;
        if (status >= 400) {
            check(map(map(map(Loaded.DOCUMENT, "components"), "schemas"), "Error"), body, where, "$");
            return;
        }
        if (operation == null) {
            throw new AssertionError("openapi.yaml에 없는 경로가 성공했다: " + where);
        }
        Map<String, Object> response = map(map(operation.definition(), "responses"), Integer.toString(status));
        if (response == null) {
            throw new AssertionError("openapi.yaml에 없는 성공 상태: " + where);
        }
        Map<String, Object> content = map(response, "content");
        if (content == null) {
            if (!body.isEmpty()) {
                throw new AssertionError("본문이 없어야 한다: " + where);
            }
            return;
        }
        check(map(map(content, "application/json"), "schema"), body, where, "$");
    }

    private static List<Operation> operations(Map<String, Object> document) {
        List<Operation> operations = new ArrayList<>();
        map(document, "paths").forEach((path, item) -> cast(item).forEach((method, definition) -> operations.add(
                new Operation(
                        method.toUpperCase(java.util.Locale.ROOT) + " " + path,
                        Pattern.compile(path.replaceAll("\\{[^}]+}", "[^/]+")),
                        java.util.Arrays.stream(path.split("/")).filter(part -> !part.startsWith("{")).count(),
                        cast(definition)))));
        return operations;
    }

    private static void check(Map<String, Object> declared, JsonNode value, String where, String at) {
        Map<String, Object> schema = declared;
        if (schema.get("anyOf") instanceof List<?> options) {
            if (value.isNull()) {
                return;
            }
            schema = cast(options.get(0));
        }
        if (schema.get("$ref") instanceof String ref) {
            schema = map(map(map(Loaded.DOCUMENT, "components"), "schemas"), ref.substring(ref.lastIndexOf('/') + 1));
        }
        List<?> types = schema.get("type") instanceof List<?> list ? list : java.util.Collections.singletonList(schema.get("type"));
        if (types.get(0) == null || value.isNull() && types.contains("null")) {
            return;
        }
        boolean matches = switch ((String) types.get(0)) {
            case "string" -> value.isString();
            case "integer" -> value.isIntegralNumber();
            case "boolean" -> value.isBoolean();
            case "array" -> value.isArray();
            case "object" -> value.isObject();
            default -> false;
        };
        if (!matches) {
            throw new AssertionError(where + " " + at + ": " + types + "이어야 하는데 " + value);
        }
        if (schema.get("enum") instanceof List<?> allowed && !allowed.contains(value.asString())) {
            throw new AssertionError(where + " " + at + ": 문서에 없는 값 " + value);
        }
        if (value.isArray()) {
            Map<String, Object> items = map(schema, "items");
            for (JsonNode item : value) {
                check(items, item, where, at + "[]");
            }
        }
        if (value.isObject()) {
            checkObject(schema, value, where, at);
        }
    }

    private static void checkObject(Map<String, Object> schema, JsonNode value, String where, String at) {
        Map<String, Object> properties = map(schema, "properties");
        if (properties == null) {
            Map<String, Object> additional = map(schema, "additionalProperties");
            value.properties().forEach(field -> check(additional, field.getValue(), where, at + "." + field.getKey()));
            return;
        }
        if (schema.get("required") instanceof List<?> required) {
            for (Object name : required) {
                if (!value.has((String) name)) {
                    throw new AssertionError(where + " " + at + ": 빠진 필드 " + name);
                }
            }
        }
        value.properties().forEach(field -> {
            Map<String, Object> property = map(properties, field.getKey());
            if (property == null) {
                throw new AssertionError(where + " " + at + ": 문서에 없는 필드 " + field.getKey());
            }
            check(property, field.getValue(), where, at + "." + field.getKey());
        });
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Object value) {
        return (Map<String, Object>) value;
    }

    private static Map<String, Object> map(Map<String, Object> parent, String key) {
        Object value = parent.get(key);
        return value == null ? null : new LinkedHashMap<>(cast(value));
    }
}
