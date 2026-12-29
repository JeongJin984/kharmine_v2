package com.kharmine.common.domain.report;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;

/**
 * 리포트 태그 이름 규칙 (SPEC 8장 태그 규칙). 순수 계산이다.
 *
 * <ul>
 *   <li>앞뒤 공백 제거, 연속 공백은 하나로, 유니코드 NFC 정규화.</li>
 *   <li>1~30자. {@code #}·{@code ,}·줄바꿈 금지.</li>
 *   <li>영문 대소문자를 구분하지 않고 같은 태그로 본다. 표시는 처음 쓴 모양을 유지한다.</li>
 * </ul>
 */
public final class TagRules {

    public static final int NAME_MAX = 30;
    public static final int MAX_PER_REPORT = 10;
    public static final int MAX_PER_USER = 200;

    /** {@code display}는 화면에 보일 모양, {@code normalized}는 같은 태그인지 비교하는 키. */
    public record TagName(String display, String normalized) {
    }

    private TagRules() {
    }

    public static TagName parse(String raw) {
        if (raw == null) {
            throw invalid("태그 이름을 입력해 주세요.");
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '#' || c == ',' || c == '\n' || c == '\r' || Character.isISOControl(c)) {
                throw invalid("태그 이름에는 #, 쉼표, 줄바꿈을 쓸 수 없습니다.");
            }
        }
        // NFC로 맞춘 뒤 공백을 정리한다(전각 공백 등 유니코드 공백 포함).
        String display = Normalizer.normalize(raw, Normalizer.Form.NFC)
                .replaceAll("[\\s\\p{Z}]+", " ")
                .strip();
        int length = display.codePointCount(0, display.length());
        if (length < 1 || length > NAME_MAX) {
            throw invalid("태그 이름은 1~" + NAME_MAX + "자로 입력해 주세요.");
        }
        // 소문자로 바꾼 뒤 다시 NFC로 맞춘다(변환으로 조합이 달라지는 글자 대비).
        String normalized = Normalizer.normalize(display.toLowerCase(Locale.ROOT), Normalizer.Form.NFC);
        if (normalized.codePointCount(0, normalized.length()) > NAME_MAX) {
            throw invalid("태그 이름은 1~" + NAME_MAX + "자로 입력해 주세요.");
        }
        return new TagName(display, normalized);
    }

    /** 검색어를 태그와 같은 방식으로 맞춘다. 앞의 {@code #}은 뗀다. 규칙에 안 맞아도 오류가 아니라 결과가 없을 뿐이다. */
    public static String normalizedSearch(String raw) {
        String text = Normalizer.normalize(raw, Normalizer.Form.NFC).replaceAll("[\\s\\p{Z}]+", " ").strip();
        String name = text.startsWith("#") ? text.substring(1).strip() : text;
        return Normalizer.normalize(name.toLowerCase(Locale.ROOT), Normalizer.Form.NFC);
    }

    /** 태그 검색어(자동 완성·필터). 비어 있으면 null. 태그 이름보다 길면 400. */
    public static String searchKey(String raw) {
        String key = raw == null ? "" : normalizedSearch(raw);
        if (key.codePointCount(0, key.length()) > NAME_MAX) {
            throw new DomainException(
                    ErrorCode.INVALID_REQUEST, "태그 검색어는 " + NAME_MAX + "자까지 쓸 수 있습니다.", Map.of("field", "tag"));
        }
        return key.isEmpty() ? null : key;
    }

    private static DomainException invalid(String message) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", "tags"));
    }
}
