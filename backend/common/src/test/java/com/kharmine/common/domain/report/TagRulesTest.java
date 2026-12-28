package com.kharmine.common.domain.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.report.TagRules.TagName;
import java.text.Normalizer;
import org.junit.jupiter.api.Test;

/** 태그 이름 규칙 단위 테스트 (SPEC 8장 태그 규칙, AT-75). */
class TagRulesTest {

    @Test
    void whitespaceCaseAndUnicodeFormDoNotMakeDifferentTags() {
        TagName plain = TagRules.parse("Growth");
        assertThat(plain.display()).isEqualTo("Growth");
        assertThat(plain.normalized()).isEqualTo("growth");
        assertThat(TagRules.parse("  growth ").normalized()).isEqualTo("growth");
        assertThat(TagRules.parse("GROWTH").normalized()).isEqualTo("growth");

        // NFD로 적어도 NFC로 적은 것과 같은 태그다.
        String nfc = Normalizer.normalize("배당 café", Normalizer.Form.NFC);
        String nfd = Normalizer.normalize("배당 café", Normalizer.Form.NFD);
        assertThat(nfd).isNotEqualTo(nfc);
        assertThat(TagRules.parse(nfd).normalized()).isEqualTo(TagRules.parse(nfc).normalized());
        assertThat(TagRules.parse(nfd).display()).isEqualTo(nfc);

        // 연속 공백(전각 공백 포함)은 하나로.
        assertThat(TagRules.parse("장기   성장\u3000주").display()).isEqualTo("장기 성장 주");
    }

    @Test
    void lengthIsOneToThirtyCharactersAfterCleaning() {
        assertThat(TagRules.parse("가".repeat(30)).display()).hasSize(30);
        assertThat(TagRules.parse("  " + "a".repeat(30) + "  ").display()).hasSize(30);
        for (String bad : new String[] {null, "", "   ", "가".repeat(31)}) {
            assertThatThrownBy(() -> TagRules.parse(bad)).isInstanceOf(DomainException.class);
        }
    }

    @Test
    void hashCommaAndLineBreaksAreForbidden() {
        for (String bad : new String[] {"#태그", "a,b", "줄\n바꿈", "줄\r바꿈", "탭\t문자", "널\u0000"}) {
            assertThatThrownBy(() -> TagRules.parse(bad)).as(bad).isInstanceOf(DomainException.class);
        }
        // 그 밖의 기호는 된다.
        assertThat(TagRules.parse("S&P 500").display()).isEqualTo("S&P 500");
        assertThat(TagRules.parse("<b>굵게</b>").display()).isEqualTo("<b>굵게</b>");
    }
}
