package com.kharmine.common.domain.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.report.ReportRules.OutlineEntry;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 리포트 규칙 단위 테스트 (SPEC 8장, AT-69·70). */
class ReportRulesTest {

    @Test
    void outlineUsesSecondAndThirdLevelHeadingsWithSequentialAnchors() {
        String markdown = """
                # 리포트 안의 큰 제목
                본문

                ## 투자 목적
                ### 세부 가정
                #### 너무 깊은 제목
                ## 핵심 가설 ##
                """;

        List<OutlineEntry> outline = ReportRules.outline(markdown);

        // '#'은 리포트 제목 전용이라 2단계로 낮춘다. 4단계 이상은 목차에 넣지 않지만 순번은 건너뛴다.
        assertThat(outline).containsExactly(
                new OutlineEntry(2, "리포트 안의 큰 제목", "sec-1"),
                new OutlineEntry(2, "투자 목적", "sec-2"),
                new OutlineEntry(3, "세부 가정", "sec-3"),
                new OutlineEntry(2, "핵심 가설", "sec-5"));
    }

    @Test
    void anchorsNeverComeFromUserText() {
        // AT-70: 제목에 HTML·스크립트를 넣어도 anchor는 순번뿐이다.
        List<OutlineEntry> outline = ReportRules.outline("""
                ## <script>alert(1)</script>
                ## <img id="getElementById" name="body">
                ## sec-1
                """);

        assertThat(outline).extracting(OutlineEntry::anchor).containsExactly("sec-1", "sec-2", "sec-3");
        assertThat(outline).allSatisfy(entry -> assertThat(entry.anchor()).matches("sec-\\d+"));
        // 텍스트는 그대로 돌려준다. 화면이 글자로만 출력한다.
        assertThat(outline.get(0).text()).isEqualTo("<script>alert(1)</script>");
    }

    @Test
    void headingsInsideCodeBlocksAreIgnored() {
        List<OutlineEntry> outline = ReportRules.outline("""
                ## 진짜 제목
                ```
                ## 코드 안의 줄
                ```
                ~~~
                ### 이것도 코드
                ~~~
                #제목아님
                    ## 들여쓴 코드
                ## 끝
                """);

        assertThat(outline).extracting(OutlineEntry::text).containsExactly("진짜 제목", "끝");
        assertThat(ReportRules.outline(null)).isEmpty();
        assertThat(ReportRules.outline("")).isEmpty();
    }

    @Test
    void readingTimeIsAboutFiveHundredCharactersPerMinute() {
        assertThat(ReportRules.readingMinutes(null)).isEqualTo(1);
        assertThat(ReportRules.readingMinutes("가".repeat(500))).isEqualTo(1);
        assertThat(ReportRules.readingMinutes("가".repeat(501))).isEqualTo(2);
        assertThat(ReportRules.readingMinutes("가".repeat(50_000))).isEqualTo(100);
    }

    @Test
    void publishingNeedsATitleAndDraftsOnlyCheckLengths() {
        // AT-69: 제목 없이 발행 422.
        assertThatCode(() -> ReportRules.validateDraft(null, null, null)).doesNotThrowAnyException();
        assertThatCode(() -> ReportRules.requirePublishable("제목", null, "")).doesNotThrowAnyException();
        for (String title : new String[] {null, "", "   "}) {
            assertThatThrownBy(() -> ReportRules.requirePublishable(title, null, "본문"))
                    .isInstanceOfSatisfying(DomainException.class, e -> {
                        assertThat(e.code()).isEqualTo(ErrorCode.REPORT_INVALID);
                        assertThat(e.details()).containsKey("reportTitle");
                    });
        }
        assertThatThrownBy(() -> ReportRules.validateDraft("가".repeat(121), "가".repeat(301), "가".repeat(50_001)))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.details())
                        .containsKeys("reportTitle", "reportSummary", "body"));
        assertThatCode(() -> ReportRules.validateDraft("가".repeat(120), "가".repeat(300), "가".repeat(50_000)))
                .doesNotThrowAnyException();
    }
}
