package com.kharmine.common.domain.community;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.report.TagRules;
import com.kharmine.common.domain.report.TagRules.TagName;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 커뮤니티 글·댓글·신고의 입력 규칙 (SPEC 10장). 순수 검증이다. */
public final class CommunityRules {

    public static final int TITLE_MAX = 120;
    public static final int POST_BODY_MAX = 20_000;
    public static final int COMMENT_BODY_MAX = 2_000;
    public static final int REPORT_DESCRIPTION_MAX = 1_000;
    public static final int SEARCH_MIN = 2;
    public static final int SEARCH_MAX = 50;
    public static final int TAGS_MAX = 10;

    public enum ContentStatus {
        VISIBLE,
        /** 운영자가 숨김. 작성자와 운영 권한자만 본다. */
        HIDDEN,
        DELETED
    }

    public enum ReportTarget {
        POST,
        COMMENT
    }

    public enum ReportReason {
        SPAM,
        ABUSE,
        PERSONAL_INFO,
        OTHER
    }

    private CommunityRules() {
    }

    public static String title(String raw) {
        String value = raw == null ? "" : raw.strip();
        if (value.isEmpty() || length(value) > TITLE_MAX) {
            throw invalid("title", "제목은 1~" + TITLE_MAX + "자로 입력해 주세요.");
        }
        return value;
    }

    public static String postBody(String raw) {
        String value = raw == null ? "" : raw;
        if (value.isBlank() || length(value) > POST_BODY_MAX) {
            throw invalid("bodyMarkdown", "본문은 1~" + POST_BODY_MAX + "자로 입력해 주세요.");
        }
        return value;
    }

    public static String commentBody(String raw) {
        String value = raw == null ? "" : raw;
        if (value.isBlank() || length(value) > COMMENT_BODY_MAX) {
            throw invalid("bodyMarkdown", "댓글은 1~" + COMMENT_BODY_MAX + "자로 입력해 주세요.");
        }
        return value;
    }

    /** 글 태그 0~10개. 이름 규칙은 리포트 태그와 같다. 같은 태그를 두 번 쓰면 처음 것만 남긴다. */
    public static List<TagName> tags(List<String> raw) {
        if (raw == null) {
            return List.of();
        }
        Map<String, TagName> unique = new LinkedHashMap<>();
        for (String name : raw) {
            TagName tag = TagRules.parse(name);
            unique.putIfAbsent(tag.normalized(), tag);
        }
        if (unique.size() > TAGS_MAX) {
            throw invalid("tags", "태그는 " + TAGS_MAX + "개까지 붙일 수 있습니다.");
        }
        return List.copyOf(unique.values());
    }

    public static String reportDescription(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if (length(raw) > REPORT_DESCRIPTION_MAX) {
            throw invalid("description", "설명은 " + REPORT_DESCRIPTION_MAX + "자까지 입력할 수 있습니다.");
        }
        return raw.strip();
    }

    /** 검색어: 앞뒤 공백을 떼고 2~50자. 비어 있으면 null(검색 안 함). */
    public static String searchQuery(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.strip();
        if (length(value) < SEARCH_MIN || length(value) > SEARCH_MAX) {
            throw invalid("q", "검색어는 " + SEARCH_MIN + "~" + SEARCH_MAX + "자로 입력해 주세요.");
        }
        return value;
    }

    private static int length(String text) {
        return text.codePointCount(0, text.length());
    }

    private static DomainException invalid(String field, String message) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }
}
