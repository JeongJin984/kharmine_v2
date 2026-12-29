package com.kharmine.mcp.tools;

import com.kharmine.common.application.identity.OneTimeTokens;
import com.kharmine.common.domain.portfolio.TargetKey;
import com.kharmine.common.domain.valuation.AssetValuation.Freshness;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 도구들이 함께 쓰는 인자·응답 규칙. 금액·수량·비중은 문자열로 답한다. */
@Component
class ToolSupport {

    static final String ID = "{\"type\":\"string\",\"format\":\"uuid\"}";
    static final String REQUEST_KEY = """
            {"type":"string","pattern":"^[A-Za-z0-9._~-]{8,128}$",
             "description":"중복 생성을 막는 키. 새로 만들 때마다 새 값을, 같은 요청을 다시 보낼 때는 같은 값을 쓴다."}""";
    static final String VERSION = """
            {"type":"integer","description":"마지막으로 읽은 version. 그 사이 바뀌었으면 거부한다"}""";

    private static final Pattern REQUEST_KEY_FORMAT = Pattern.compile("[A-Za-z0-9._~-]{8,128}");

    private final JsonMapper json;
    private final String publicOrigin;

    ToolSupport(JsonMapper json, @Value("${APP_PUBLIC_ORIGIN:http://localhost:8088}") String publicOrigin) {
        this.json = json;
        this.publicOrigin = publicOrigin;
    }

    ObjectNode object() {
        return json.createObjectNode();
    }

    String url(String path) {
        return publicOrigin + path;
    }

    String hash(JsonNode arguments) {
        return OneTimeTokens.sha256Hex(json.writeValueAsString(arguments));
    }

    static String requestKey(Arguments args) {
        String key = args.requiredText("requestKey");
        if (!REQUEST_KEY_FORMAT.matcher(key).matches()) {
            throw Arguments.invalid("requestKey", "영문·숫자·._~- 8~128자여야 합니다.");
        }
        return key;
    }

    static TargetKey key(Arguments item) {
        if (item.has("instrumentId") == item.has("currency")) {
            throw Arguments.invalid("instrumentId", "instrumentId와 currency 중 하나만 써 주세요.");
        }
        return item.has("instrumentId")
                ? TargetKey.security(item.requiredId("instrumentId"))
                : TargetKey.parse("CASH:" + currency(item));
    }

    static String currency(Arguments item) {
        String currency = item.requiredText("currency");
        if (!currency.matches("[A-Z]{3}")) {
            throw Arguments.invalid("currency", "KRW 같은 통화 코드여야 합니다.");
        }
        return currency;
    }

    /** 되돌릴 수 없는 일은 지금 이름을 그대로 적어야 한다. 엉뚱한 ID로 지우는 것을 막는다. */
    static void requireSameName(Arguments args, String name) {
        if (!args.requiredText("confirmName").strip().equals(name)) {
            throw Arguments.invalid("confirmName", "지금 이름과 다릅니다. 이름을 사용자에게 보여 주고 확인받으세요.");
        }
    }

    /** 끝자리 0이 없는 십진 문자열. 값이 없으면 null이다(0으로 바꾸지 않는다). */
    static String decimal(BigDecimal value) {
        return value == null ? null : value.signum() == 0 ? "0" : value.stripTrailingZeros().toPlainString();
    }

    static String text(Object value) {
        return value == null ? null : value.toString();
    }

    /** 값을 그대로 믿지 않게 모의 시세와 오래된 가격을 함께 알린다. */
    static void priceNotice(ObjectNode node, PriceSource source, Freshness freshness, boolean refreshRequested) {
        List<String> notices = new ArrayList<>();
        if (source == PriceSource.MOCK || source == PriceSource.MIXED) {
            notices.add("데모(모의) 시세로 계산한 값이 있습니다. 실제 가격이 아닙니다.");
        }
        if (freshness != null && freshness != Freshness.FRESH) {
            notices.add("오래됐거나 아직 없는 가격이 있습니다."
                    + (refreshRequested ? " 새 가격을 요청했으니 10초쯤 뒤에 다시 읽어 주세요." : ""));
        }
        if (!notices.isEmpty()) {
            node.put("notice", String.join(" ", notices));
        }
    }

    static int limit(Arguments args) {
        if (!args.has("limit")) {
            return 50;
        }
        int limit = args.requiredInt("limit");
        if (limit < 1 || limit > 100) {
            throw Arguments.invalid("limit", "1~100이어야 합니다.");
        }
        return limit;
    }

    static String cursor(Object... parts) {
        List<String> values = new ArrayList<>();
        for (Object part : parts) {
            values.add(part.toString());
        }
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(String.join("|", values).getBytes(StandardCharsets.UTF_8));
    }

    /** 조회 조건은 언제나 소유자와 가상 범위로 다시 걸리므로 cursor에는 위치만 있다. */
    static String[] cursorParts(Arguments args, int count) {
        try {
            String[] parts = new String(
                    Base64.getUrlDecoder().decode(args.requiredText("cursor")), StandardCharsets.UTF_8).split("\\|");
            if (parts.length == count) {
                return parts;
            }
        } catch (IllegalArgumentException e) {
            // 아래에서 같은 오류로 답한다.
        }
        throw badCursor();
    }

    static com.kharmine.common.domain.error.DomainException badCursor() {
        return Arguments.invalid("cursor", "앞 응답의 nextCursor를 그대로 넣어 주세요.");
    }
}
