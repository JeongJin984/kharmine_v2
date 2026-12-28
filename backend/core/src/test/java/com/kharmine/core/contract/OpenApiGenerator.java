package com.kharmine.core.contract;

import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.contract.RestApiSpec.Endpoint;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ValueConstants;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * 컨트롤러와 요청·응답 record에서 OpenAPI 3.1 문서를 만든다. 성공 상태·조건·설명은 REST_API 문서의 표에서 온다.
 * 타입으로 알 수 없는 것(요청 필드의 필수 여부, 업무 규칙)은 넣지 않는다. 그 기준은 REST_API 문서다.
 */
final class OpenApiGenerator {

    private static final String BASE = "/api/v1";

    private final Map<String, Object> schemas = new TreeMap<>();
    private final Map<String, Class<?>> schemaTypes = new TreeMap<>();

    static Map<String, HandlerMethod> endpoints(RequestMappingHandlerMapping mapping) {
        Map<String, HandlerMethod> found = new TreeMap<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : mapping.getHandlerMethods().entrySet()) {
            for (String path : entry.getKey().getPatternValues()) {
                if (path.startsWith(BASE + "/")) {
                    entry.getKey().getMethodsCondition().getMethods().forEach(method ->
                            found.put(method.name() + " " + path.substring(BASE.length()), entry.getValue()));
                }
            }
        }
        return found;
    }

    Map<String, Object> generate(RequestMappingHandlerMapping mapping, Map<String, Endpoint> spec) {
        Map<String, Object> paths = new TreeMap<>();
        endpoints(mapping).forEach((key, handler) -> {
            Endpoint endpoint = spec.get(key);
            if (endpoint == null) {
                throw new IllegalStateException("REST_API 문서에 없는 엔드포인트: " + key);
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> item =
                    (Map<String, Object>) paths.computeIfAbsent(endpoint.path(), path -> new LinkedHashMap<>());
            item.put(endpoint.method().toLowerCase(java.util.Locale.ROOT), operation(endpoint, handler, mapping));
        });
        schemas.put("Error", object(ordered(
                "error", object(ordered(
                        "code", ordered("type", "string", "enum",
                                Arrays.stream(ErrorCode.values()).map(Enum::name).toList()),
                        "message", ordered("type", "string"),
                        "details", ordered("type", "object", "additionalProperties", ordered("type", "string"))),
                        List.of("code", "message")),
                "meta", object(ordered("requestId", nullable(ordered("type", "string"))), List.of("requestId"))),
                List.of("error", "meta")));

        return ordered(
                "openapi", "3.1.0",
                "info", ordered(
                        "title", "Kharmine 사용자 REST API",
                        "version", "1",
                        "description", "이 파일은 컨트롤러에서 만든다. 직접 고치지 않는다(다시 만들기: docs/test-results.md). "
                                + "규칙과 오류 코드의 뜻은 spec/core/KHARMINE_REST_API.md가 기준이다. "
                                + "금액·수량·비율은 Decimal 문자열이고, null은 값이 없다는 뜻이다(0이 아니다)."),
                "servers", List.of(ordered("url", BASE)),
                "security", List.of(ordered("session", List.of())),
                "paths", paths,
                "components", ordered(
                        "securitySchemes", ordered("session", ordered(
                                "type", "apiKey", "in", "cookie", "name", "KHARMINE_SESSION")),
                        "schemas", schemas));
    }

    private Map<String, Object> operation(Endpoint endpoint, HandlerMethod handler, RequestMappingHandlerMapping mapping) {
        Method method = handler.getMethod();
        List<Object> parameters = new ArrayList<>();
        Map<String, Object> requestBody = null;
        for (int i = 0; i < method.getParameterCount(); i++) {
            Parameter parameter = method.getParameters()[i];
            String name = handler.getMethodParameters()[i].getParameterName();
            if (name == null) {
                name = parameter.getName();
            }
            PathVariable path = parameter.getAnnotation(PathVariable.class);
            RequestParam query = parameter.getAnnotation(RequestParam.class);
            RequestHeader header = parameter.getAnnotation(RequestHeader.class);
            if (path != null) {
                parameters.add(parameter("path", path.value().isEmpty() ? name : path.value(), true, parameter));
            } else if (query != null) {
                boolean required = query.required() && query.defaultValue().equals(ValueConstants.DEFAULT_NONE);
                parameters.add(parameter("query", query.name().isEmpty() ? name : query.name(), required, parameter));
            } else if (header != null) {
                String headerName = header.name().isEmpty() ? name : header.name();
                // 코드에서는 선택이지만(없을 때 428·400을 직접 만든다) 표에 I·M이 있으면 계약상 필수다.
                parameters.add(parameter("header", headerName, requires(endpoint, headerName), parameter));
            } else if (parameter.isAnnotationPresent(RequestBody.class)) {
                Map<String, Object> content = new LinkedHashMap<>();
                consumes(endpoint, mapping).forEach(type ->
                        content.put(type, ordered("schema", schema(parameter.getParameterizedType(), Map.of()))));
                requestBody = ordered("required", true, "content", content);
            }
        }
        if (!endpoint.method().equals("GET")) {
            parameters.add(ordered("name", "X-CSRF-TOKEN", "in", "header", "required", true,
                    "schema", ordered("type", "string")));
        }

        Map<String, Object> success = ordered("description", "성공");
        Type body = responseBody(method.getGenericReturnType());
        if (body != null) {
            success.put("content", ordered("application/json", ordered("schema", schema(body, Map.of()))));
        }
        Map<String, Object> operation = ordered(
                "operationId", method.getDeclaringClass().getSimpleName().replace("Controller", "") + "_" + method.getName(),
                "summary", endpoint.description());
        if (!endpoint.conditions().isEmpty()) {
            operation.put("x-conditions", endpoint.conditions());
        }
        if (endpoint.conditions().equals("없음") || endpoint.conditions().equals("비로그인")) {
            operation.put("security", List.of());
        }
        if (!parameters.isEmpty()) {
            operation.put("parameters", parameters);
        }
        if (requestBody != null) {
            operation.put("requestBody", requestBody);
        }
        Map<String, Object> responses = new LinkedHashMap<>();
        endpoint.successStatuses().forEach(status -> responses.put(Integer.toString(status), success));
        responses.put("default", ordered("description", "오류", "content", ordered("application/json",
                        ordered("schema", ordered("$ref", "#/components/schemas/Error")))));
        operation.put("responses", responses);
        return operation;
    }

    private static List<String> consumes(Endpoint endpoint, RequestMappingHandlerMapping mapping) {
        List<String> types = new ArrayList<>();
        mapping.getHandlerMethods().keySet().stream()
                .filter(info -> info.getPatternValues().contains(BASE + endpoint.path())
                        && info.getMethodsCondition().getMethods().stream()
                                .anyMatch(method -> method.name().equals(endpoint.method())))
                .forEach(info -> info.getConsumesCondition().getConsumableMediaTypes()
                        .forEach(type -> types.add(type.toString())));
        return types.isEmpty() ? List.of("application/json") : types.stream().sorted().toList();
    }

    private static boolean requires(Endpoint endpoint, String header) {
        List<String> flags = Arrays.stream(endpoint.conditions().split(",")).map(String::strip).toList();
        return switch (header) {
            case "Idempotency-Key" -> flags.contains("I");
            case "If-Match" -> flags.stream().anyMatch(flag -> flag.equals("M") || flag.startsWith("M("));
            default -> false;
        };
    }

    private Map<String, Object> parameter(String in, String name, boolean required, Parameter parameter) {
        return ordered("name", name, "in", in, "required", required, "schema",
                schema(parameter.getParameterizedType(), Map.of()));
    }

    /** 봉투까지 포함한 응답 본문 타입. 본문이 없으면 null. */
    private static Type responseBody(Type returned) {
        Type type = returned;
        if (type instanceof ParameterizedType generic && generic.getRawType() == ResponseEntity.class) {
            type = generic.getActualTypeArguments()[0];
        }
        if (type == Void.class || type == void.class) {
            return null;
        }
        if (!(type instanceof ParameterizedType generic) || generic.getRawType() != ApiResponse.class) {
            throw new IllegalStateException("응답 봉투(ApiResponse)가 아닌 반환 타입: " + returned);
        }
        return type;
    }

    private Map<String, Object> schema(Type type, Map<TypeVariable<?>, Type> bindings) {
        if (type instanceof TypeVariable<?> variable) {
            return schema(bindings.get(variable), bindings);
        }
        if (type instanceof ParameterizedType generic) {
            Class<?> raw = (Class<?>) generic.getRawType();
            Type[] arguments = Arrays.stream(generic.getActualTypeArguments())
                    .map(argument -> argument instanceof TypeVariable<?> variable ? bindings.get(variable) : argument)
                    .toArray(Type[]::new);
            if (Collection.class.isAssignableFrom(raw)) {
                return ordered("type", "array", "items", schema(arguments[0], bindings));
            }
            if (Map.class.isAssignableFrom(raw)) {
                return ordered("type", "object", "additionalProperties", schema(arguments[1], bindings));
            }
            if (raw.isRecord()) {
                Map<TypeVariable<?>, Type> own = new LinkedHashMap<>();
                for (int i = 0; i < arguments.length; i++) {
                    own.put(raw.getTypeParameters()[i], arguments[i]);
                }
                return record(raw, own);
            }
            throw new IllegalStateException("알 수 없는 타입: " + type);
        }
        Class<?> raw = (Class<?>) type;
        if (raw == Object.class) {
            return ordered();
        }
        if (raw == String.class) {
            return ordered("type", "string");
        }
        if (raw == UUID.class) {
            return ordered("type", "string", "format", "uuid");
        }
        if (raw == Instant.class) {
            return ordered("type", "string", "format", "date-time");
        }
        if (raw == LocalDate.class) {
            return ordered("type", "string", "format", "date");
        }
        if (raw == int.class || raw == Integer.class || raw == long.class || raw == Long.class) {
            return ordered("type", "integer");
        }
        if (raw == boolean.class || raw == Boolean.class) {
            return ordered("type", "boolean");
        }
        if (raw.isEnum()) {
            return ordered("type", "string", "enum",
                    Arrays.stream(raw.getEnumConstants()).map(value -> ((Enum<?>) value).name()).toList());
        }
        if (raw.isRecord()) {
            return component(raw);
        }
        // float·double·BigDecimal은 응답에 나올 수 없다(Decimal 문자열 규칙).
        throw new IllegalStateException("API 계약에 쓸 수 없는 타입: " + raw);
    }

    private Map<String, Object> component(Class<?> raw) {
        String name = raw.getSimpleName();
        Class<?> existing = schemaTypes.get(name);
        if (existing != null && existing != raw) {
            name = raw.getEnclosingClass().getSimpleName().replace("Dtos", "").replace("Controller", "") + name;
        }
        if (schemaTypes.putIfAbsent(name, raw) == null) {
            schemas.put(name, record(raw, Map.of()));
        }
        return ordered("$ref", "#/components/schemas/" + name);
    }

    private Map<String, Object> record(Class<?> raw, Map<TypeVariable<?>, Type> bindings) {
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> names = new ArrayList<>();
        for (RecordComponent component : raw.getRecordComponents()) {
            Map<String, Object> schema = schema(component.getGenericType(), bindings);
            boolean envelope = raw == ApiResponse.class || component.getType().isPrimitive()
                    || Collection.class.isAssignableFrom(component.getType());
            properties.put(component.getName(), envelope ? schema : nullable(schema));
            names.add(component.getName());
        }
        // 요청 record는 필수 여부를 타입으로 알 수 없으므로 required를 쓰지 않는다.
        boolean request = raw.getSimpleName().matches(".*(Request|Patch|Input|Body)");
        return object(properties, request ? List.of() : names);
    }

    private static Map<String, Object> nullable(Map<String, Object> schema) {
        if (schema.containsKey("$ref") || !schema.containsKey("type")) {
            return schema.isEmpty() ? schema : ordered("anyOf", List.of(schema, ordered("type", "null")));
        }
        Map<String, Object> copy = new LinkedHashMap<>(schema);
        copy.put("type", List.of(schema.get("type"), "null"));
        if (schema.get("enum") instanceof List<?> values) {
            List<Object> withNull = new ArrayList<>(values);
            withNull.add(null);
            copy.put("enum", withNull);
        }
        return copy;
    }

    private static Map<String, Object> object(Map<String, Object> properties, List<String> required) {
        Map<String, Object> schema = ordered("type", "object", "properties", new LinkedHashMap<>(properties));
        if (!required.isEmpty()) {
            schema.put("required", required);
        }
        return schema;
    }

    private static Map<String, Object> ordered(Object... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }
}
