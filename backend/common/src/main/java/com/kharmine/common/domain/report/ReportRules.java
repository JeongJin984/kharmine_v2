package com.kharmine.common.domain.report;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 리포트(투자 논리·추가 리포트 공통) 규칙 (SPEC 8장). 순수 계산이다.
 *
 * <ul>
 *   <li>제목 1~120자(발행 시 필수), 요약 ≤300자(일반 텍스트), 본문 ≤50,000자.</li>
 *   <li>목차는 본문의 {@code ##}·{@code ###} 제목으로 만든다. {@code #}은 리포트 제목 전용이라 {@code ##}로 낮춘다.</li>
 *   <li>제목의 anchor는 {@code sec-} + 순번이다. 사용자 텍스트로 id를 만들지 않는다(DOM clobbering 방지).</li>
 *   <li>읽기 시간은 한글 기준 분당 약 500자, 최소 1분.</li>
 * </ul>
 */
public final class ReportRules {

    public static final int TITLE_MAX = 120;
    public static final int SUMMARY_MAX = 300;
    public static final int BODY_MAX = 50_000;
    private static final int CHARS_PER_MINUTE = 500;
    private static final int HEADING_TEXT_MAX = 200;

    private static final Pattern HEADING = Pattern.compile("^ {0,3}(#{1,6})\\s+(.+?)\\s*#*\\s*$");
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(```+|~~~+)");

    /** 목차 한 줄. level은 2 또는 3. */
    public record OutlineEntry(int level, String text, String anchor) {
    }

    private ReportRules() {
    }

    /** 초안 검증: 길이만 본다(제목이 없어도 저장된다). */
    public static void validateDraft(String title, String summary, String body) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (title != null && length(title) > TITLE_MAX) {
            errors.put("reportTitle", "제목은 " + TITLE_MAX + "자까지 입력할 수 있습니다.");
        }
        if (summary != null && length(summary) > SUMMARY_MAX) {
            errors.put("reportSummary", "요약은 " + SUMMARY_MAX + "자까지 입력할 수 있습니다.");
        }
        if (body != null && length(body) > BODY_MAX) {
            errors.put("body", "본문은 " + BODY_MAX + "자까지 입력할 수 있습니다.");
        }
        throwIfAny(errors);
    }

    /** 발행 검증: 제목 필수. */
    public static void requirePublishable(String title, String summary, String body) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (title == null || title.isBlank()) {
            errors.put("reportTitle", "리포트 제목을 입력해 주세요.");
        }
        throwIfAny(errors);
        validateDraft(title, summary, body);
    }

    public static List<OutlineEntry> outline(String markdown) {
        List<OutlineEntry> entries = new ArrayList<>();
        if (markdown == null) {
            return entries;
        }
        String openFence = null;
        int sequence = 0;
        // 줄 구분은 CommonMark와 같게 \r\n, \r, \n만 본다(화면 렌더러와 줄 번호·제목 판정이 어긋나지 않게).
        for (String line : markdown.split("\\r\\n|\\r|\\n", -1)) {
            Matcher fence = FENCE.matcher(line);
            if (fence.find()) {
                String marker = fence.group(1).substring(0, 1);
                if (openFence == null) {
                    openFence = marker;
                } else if (openFence.equals(marker)) {
                    openFence = null;
                }
                continue;
            }
            if (openFence != null) {
                // 코드 블록 안의 # 줄은 제목이 아니다.
                continue;
            }
            Matcher heading = HEADING.matcher(line);
            if (!heading.matches()) {
                continue;
            }
            // 렌더러도 본문의 제목마다 같은 순번을 매긴다(목차에 넣지 않는 깊은 제목 포함).
            sequence++;
            int level = Math.max(2, heading.group(1).length());
            if (level > 3) {
                continue;
            }
            String text = heading.group(2).strip();
            if (text.codePointCount(0, text.length()) > HEADING_TEXT_MAX) {
                text = text.substring(0, text.offsetByCodePoints(0, HEADING_TEXT_MAX));
            }
            entries.add(new OutlineEntry(level, text, "sec-" + sequence));
        }
        return entries;
    }

    public static int readingMinutes(String markdown) {
        int chars = markdown == null ? 0 : length(markdown);
        return Math.max(1, (chars + CHARS_PER_MINUTE - 1) / CHARS_PER_MINUTE);
    }

    public static int length(String text) {
        return text.codePointCount(0, text.length());
    }

    private static void throwIfAny(Map<String, String> errors) {
        if (!errors.isEmpty()) {
            throw new DomainException(
                    ErrorCode.REPORT_INVALID, errors.values().iterator().next(), Map.copyOf(errors));
        }
    }
}
