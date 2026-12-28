package com.kharmine.core.api;

import com.kharmine.common.application.identity.OneTimeTokens;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 컨트롤러 공통: ETag·If-Match, Decimal 문자열, 날짜·UUID 파싱, keyset cursor (REST_API 1장). 계산은 하지 않는다. */
public final class ApiSupport {

    private static final Pattern ETAG = Pattern.compile("^\"v(\\d{1,9})\"$");
    private static final Pattern DECIMAL = Pattern.compile("^-?\\d{1,30}(\\.\\d{1,30})?$");

    private ApiSupport() {
    }

    public static String etag(int version) {
        return "\"v" + version + "\"";
    }

    /** 누락이면 428, 형식이 다르면 412. */
    public static int expectedVersion(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new DomainException(ErrorCode.PRECONDITION_REQUIRED, "변경하려는 버전을 함께 보내야 합니다.");
        }
        Matcher matcher = ETAG.matcher(ifMatch.strip());
        if (!matcher.matches()) {
            throw new DomainException(
                    ErrorCode.VERSION_CONFLICT, "다른 곳에서 먼저 바뀌었습니다. 최신 내용을 확인한 뒤 다시 시도해 주세요.");
        }
        return Integer.parseInt(matcher.group(1));
    }

    /** 금액·수량은 Decimal 문자열로 내보낸다. 값이 없으면 null(0으로 바꾸지 않는다). */
    public static String decimal(BigDecimal value) {
        return value == null ? null : value.toPlainString();
    }

    /** Decimal 문자열 입력. 지수 표기·NaN·무한대는 받지 않는다. */
    public static BigDecimal decimal(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.strip();
        if (!DECIMAL.matcher(text).matches()) {
            throw invalid(field, "숫자 형식이 올바르지 않습니다.");
        }
        return new BigDecimal(text);
    }

    public static LocalDate date(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.strip());
        } catch (DateTimeParseException e) {
            throw invalid(field, "날짜는 YYYY-MM-DD 형식이어야 합니다.");
        }
    }

    public static UUID uuid(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.strip());
        } catch (IllegalArgumentException e) {
            throw invalid(field, "식별자 형식이 올바르지 않습니다.");
        }
    }

    public static <E extends Enum<E>> E enumValue(Class<E> type, String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equals(value.strip())) {
                return constant;
            }
        }
        throw invalid(field, "허용되지 않는 값입니다.");
    }

    public static int limit(Integer requested) {
        if (requested == null) {
            return 20;
        }
        if (requested < 1 || requested > 100) {
            throw invalid("limit", "limit은 1~100이어야 합니다.");
        }
        return requested;
    }

    /**
     * cursor는 필터·정렬·인증 주체에 묶인다(REST_API 1.7). {@code binding}이 다르면 400.
     * cursor 안의 값이 접근 권한을 대신하지 않는다(쿼리에는 항상 소유자 조건이 들어간다).
     */
    public static String encodeCursor(String binding, String position) {
        String raw = OneTimeTokens.sha256Hex(binding).substring(0, 16) + "|" + position;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static String decodeCursor(String binding, String cursor) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            int separator = raw.indexOf('|');
            if (separator == 16 && raw.substring(0, 16).equals(OneTimeTokens.sha256Hex(binding).substring(0, 16))) {
                return raw.substring(17);
            }
        } catch (IllegalArgumentException e) {
            // 아래에서 같은 오류로 처리한다.
        }
        throw invalid("cursor", "cursor가 올바르지 않습니다. 다른 조건의 cursor는 다시 쓸 수 없습니다.");
    }

    public static DomainException invalid(String field, String message) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }
}
