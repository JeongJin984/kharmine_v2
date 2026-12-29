package com.kharmine.mcp.tools;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/** 도구 인자 읽기. 모르는 이름은 거부해, 잘못 쓴 인자가 조용히 무시되지 않게 한다. */
final class Arguments {

    private static final Pattern DECIMAL = Pattern.compile("-?[0-9]{1,20}(\\.[0-9]{1,12})?");

    private final JsonNode node;
    private final String prefix;

    private Arguments(JsonNode node, String prefix) {
        this.node = node;
        this.prefix = prefix;
    }

    static Arguments of(JsonNode node, String... allowed) {
        return of(node, "", Set.of(allowed));
    }

    private static Arguments of(JsonNode node, String prefix, Set<String> allowed) {
        if (!node.isObject() && !(prefix.isEmpty() && node.isMissingNode())) {
            throw invalid(prefix.isEmpty() ? "arguments" : prefix, "객체여야 합니다.");
        }
        for (String name : node.propertyNames()) {
            if (!allowed.contains(name)) {
                throw new DomainException(ErrorCode.INVALID_REQUEST,
                        (prefix.isEmpty() ? "" : prefix + "에 ") + "모르는 인자가 있습니다. 쓸 수 있는 인자: "
                                + String.join(", ", allowed.stream().sorted().toList()));
            }
        }
        return new Arguments(node, prefix);
    }

    /** 없거나 null이면 false. */
    boolean has(String name) {
        return node.hasNonNull(name);
    }

    String text(String name) {
        if (!has(name)) {
            return null;
        }
        if (!node.get(name).isString()) {
            throw invalid(path(name), "문자열이어야 합니다.");
        }
        return node.get(name).asString();
    }

    String requiredText(String name) {
        String value = text(name);
        if (value == null || value.isBlank()) {
            throw invalid(path(name), "필요합니다.");
        }
        return value;
    }

    UUID requiredId(String name) {
        try {
            return UUID.fromString(requiredText(name));
        } catch (IllegalArgumentException e) {
            throw invalid(path(name), "ID 형식이 아닙니다.");
        }
    }

    /** 없으면 null. */
    UUID id(String name) {
        return has(name) ? requiredId(name) : null;
    }

    /** 없으면 null. */
    Boolean bool(String name) {
        if (!has(name)) {
            return null;
        }
        if (!node.get(name).isBoolean()) {
            throw invalid(path(name), "true 또는 false여야 합니다.");
        }
        return node.get(name).asBoolean();
    }

    /** 없으면 null. */
    <E extends Enum<E>> E choice(String name, Class<E> type) {
        String value = text(name);
        if (value == null) {
            return null;
        }
        for (E candidate : type.getEnumConstants()) {
            if (candidate.name().equals(value)) {
                return candidate;
            }
        }
        throw invalid(path(name), "쓸 수 있는 값이 아닙니다.");
    }

    /** 없으면 null. */
    LocalDate date(String name) {
        String value = text(name);
        try {
            return value == null ? null : LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw invalid(path(name), "2026-12-29 같은 날짜여야 합니다.");
        }
    }

    /** 문자열 배열. 없으면 null이고, 빈 배열은 "모두 비움"이다. */
    List<String> texts(String name) {
        if (!has(name)) {
            return null;
        }
        if (!node.get(name).isArray() || !node.get(name).valueStream().allMatch(JsonNode::isString)) {
            throw invalid(path(name), "문자열 배열이어야 합니다.");
        }
        return node.get(name).valueStream().map(JsonNode::asString).toList();
    }

    /** ID 배열. 없으면 null이다. */
    List<UUID> ids(String name) {
        List<String> values = texts(name);
        try {
            return values == null ? null : values.stream().map(UUID::fromString).toList();
        } catch (IllegalArgumentException e) {
            throw invalid(path(name), "ID 형식이 아닙니다.");
        }
    }

    int requiredInt(String name) {
        if (!has(name) || !node.get(name).isIntegralNumber() || !node.get(name).canConvertToInt()) {
            throw invalid(path(name), "정수여야 합니다.");
        }
        return node.get(name).asInt();
    }

    /** 문자열이 기본이고 JSON 숫자도 받는다. 부동소수점을 거치지 않는다. */
    BigDecimal decimal(String name) {
        if (!has(name)) {
            return null;
        }
        JsonNode value = node.get(name);
        String text = value.isString() ? value.asString().strip()
                : value.isNumber() ? value.decimalValue().toPlainString() : "";
        if (!DECIMAL.matcher(text).matches()) {
            throw invalid(path(name), "\"12.5\"처럼 쉼표 없는 십진수여야 합니다.");
        }
        return new BigDecimal(text);
    }

    BigDecimal requiredDecimal(String name) {
        BigDecimal value = decimal(name);
        if (value == null) {
            throw invalid(path(name), "필요합니다.");
        }
        return value;
    }

    /** 없으면 빈 목록. */
    List<Arguments> list(String name, String... allowed) {
        if (!has(name)) {
            return List.of();
        }
        JsonNode items = node.get(name);
        if (!items.isArray()) {
            throw invalid(path(name), "배열이어야 합니다.");
        }
        return items.valueStream().map(item -> of(item, path(name), Set.of(allowed))).toList();
    }

    private String path(String name) {
        return prefix.isEmpty() ? name : prefix + "." + name;
    }

    static DomainException invalid(String field, String message) {
        return new DomainException(ErrorCode.INVALID_REQUEST, field + ": " + message, Map.of("field", field));
    }
}
