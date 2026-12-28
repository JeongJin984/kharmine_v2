package com.kharmine.common.domain.community;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.domain.community.BadgeRules.Badge;
import com.kharmine.common.domain.community.BadgeRules.BadgeCode;
import com.kharmine.common.domain.community.BadgeRules.InstrumentHolding;
import com.kharmine.common.domain.community.BadgeRules.Overall;
import com.kharmine.common.domain.community.CommunityRules.BoardType;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.valuation.AssetValuation.CalculationStatus;
import com.kharmine.common.domain.valuation.AssetValuation.Freshness;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 라벨 자격·문구·응답 시점 검사와 커뮤니티 입력 규칙 (SPEC 10장, AT-48·49·50). */
class BadgeRulesTest {

    private static final UUID X = UUID.fromString("018f0000-0000-7000-8000-00000000000a");
    private static final UUID Y = UUID.fromString("018f0000-0000-7000-8000-00000000000b");
    private static final Instant NOW = Instant.parse("2026-12-21T15:05:00Z");

    private static BigDecimal d(String value) {
        return new BigDecimal(value);
    }

    private static Overall complete(String total) {
        return new Overall(d(total), CalculationStatus.COMPLETE, Freshness.FRESH, PriceSource.MOCK, false);
    }

    private static List<BadgeCode> codes(List<Badge> badges, UUID instrument) {
        return badges.stream().filter(b -> b.instrumentId().equals(instrument)).map(Badge::code).toList();
    }

    @Test
    void holdingNeedsPositiveQuantityAndHighWeightNeedsTwentyPercentOfEverything() {
        // 분모는 종목·현금 전체다(미배정 포함). X 2,000,000 / 10,000,000 = 정확히 20% → 고비중.
        List<Badge> badges = BadgeRules.evaluate(
                List.of(new InstrumentHolding(X, d("40"), d("2000000")), new InstrumentHolding(Y, d("10"), d("1999999")),
                        new InstrumentHolding(UUID.randomUUID(), d("0"), d("0"))),
                complete("10000000"));

        assertThat(codes(badges, X)).containsExactly(BadgeCode.HOLDING_DECLARED, BadgeCode.HIGH_WEIGHT_DECLARED);
        // 19.99999% → 보유 중만.
        assertThat(codes(badges, Y)).containsExactly(BadgeCode.HOLDING_DECLARED);
        // 수량 0은 라벨이 없다.
        assertThat(badges).hasSize(3);
    }

    @Test
    void sameInstrumentInSeveralAccountsIsAddedUp() {
        List<Badge> badges = BadgeRules.evaluate(
                List.of(new InstrumentHolding(X, d("10"), d("1000000")), new InstrumentHolding(X, d("10"), d("1000000"))),
                complete("10000000"));

        assertThat(codes(badges, X)).containsExactly(BadgeCode.HOLDING_DECLARED, BadgeCode.HIGH_WEIGHT_DECLARED);
    }

    @Test
    void highWeightIsWithheldUnlessTheWholeRangeIsCompleteAndFresh() {
        List<InstrumentHolding> holdings = List.of(new InstrumentHolding(X, d("90"), d("9000000")));
        List<Overall> unreliable = List.of(
                new Overall(null, CalculationStatus.INCOMPLETE, Freshness.MISSING, PriceSource.MOCK, false),
                new Overall(d("10000000"), CalculationStatus.COMPLETE, Freshness.STALE, PriceSource.MOCK, false),
                new Overall(d("10000000"), CalculationStatus.COMPLETE, Freshness.FRESH, PriceSource.MOCK, true),
                new Overall(null, CalculationStatus.UNSUPPORTED, Freshness.FRESH, PriceSource.MOCK, false),
                new Overall(d("0"), CalculationStatus.ZERO_VALUE, Freshness.FRESH, null, false));
        for (Overall overall : unreliable) {
            // 보유 중은 수량만 보므로 남고, 고비중은 보류한다.
            assertThat(codes(BadgeRules.evaluate(holdings, overall), X))
                    .as(overall.toString())
                    .containsExactly(BadgeCode.HOLDING_DECLARED);
        }
        // 그 종목의 평가액을 모르면 고비중을 내지 않는다.
        assertThat(codes(BadgeRules.evaluate(List.of(new InstrumentHolding(X, d("90"), null)), complete("10000000")), X))
                .containsExactly(BadgeCode.HOLDING_DECLARED);
    }

    @Test
    void wordingSaysSelfDeclaredAndNeverVerified() {
        for (BadgeCode code : BadgeCode.values()) {
            assertThat(code.text()).contains("본인 입력");
            assertThat(code.text()).doesNotContain("인증", "대주주", "슈퍼개미", "검증");
        }
        assertThat(BadgeRules.TOOLTIP).isEqualTo("본인 입력 기준, 확인되지 않음");
        // 모의 시세로 계산한 고비중에는 데모 표시. 보유 중은 시세를 쓰지 않는다.
        assertThat(BadgeRules.demo(BadgeCode.HIGH_WEIGHT_DECLARED, PriceSource.MOCK)).isTrue();
        assertThat(BadgeRules.demo(BadgeCode.HIGH_WEIGHT_DECLARED, PriceSource.MIXED)).isTrue();
        assertThat(BadgeRules.demo(BadgeCode.HIGH_WEIGHT_DECLARED, PriceSource.LIVE)).isFalse();
        assertThat(BadgeRules.demo(BadgeCode.HOLDING_DECLARED, null)).isFalse();
    }

    @Test
    void visibilityIsRecheckedAtResponseTime() {
        Instant validUntil = NOW.plusSeconds(60);
        assertThat(BadgeRules.visible(true, true, 3, 3, false, validUntil, 7, 7, NOW)).isTrue();
        // 계정 정지·탈퇴, 동의 꺼짐, 동의 버전 바뀜, 종목 숨김, 만료, 원장 변경 → 하나라도 해당하면 숨긴다.
        assertThat(BadgeRules.visible(false, true, 3, 3, false, validUntil, 7, 7, NOW)).isFalse();
        assertThat(BadgeRules.visible(true, false, 3, 3, false, validUntil, 7, 7, NOW)).isFalse();
        assertThat(BadgeRules.visible(true, true, 4, 3, false, validUntil, 7, 7, NOW)).isFalse();
        assertThat(BadgeRules.visible(true, true, 3, 3, true, validUntil, 7, 7, NOW)).isFalse();
        assertThat(BadgeRules.visible(true, true, 3, 3, false, NOW, 7, 7, NOW)).isFalse();
        assertThat(BadgeRules.visible(true, true, 3, 3, false, validUntil, 8, 7, NOW)).isFalse();
    }

    @Test
    void communityInputRules() {
        assertThat(CommunityRules.title("  제목  ")).isEqualTo("제목");
        assertThat(CommunityRules.title("가".repeat(120))).hasSize(120);
        assertThat(CommunityRules.postBody("가".repeat(20_000))).hasSize(20_000);
        assertThat(CommunityRules.commentBody("가".repeat(2_000))).hasSize(2_000);
        assertThat(CommunityRules.searchQuery("  ")).isNull();
        assertThat(CommunityRules.searchQuery(" 삼성 ")).isEqualTo("삼성");
        List<Runnable> invalid = List.of(
                () -> CommunityRules.title(""), () -> CommunityRules.title("가".repeat(121)),
                () -> CommunityRules.postBody("  "), () -> CommunityRules.postBody("가".repeat(20_001)),
                () -> CommunityRules.commentBody(null), () -> CommunityRules.commentBody("가".repeat(2_001)),
                () -> CommunityRules.searchQuery("가"), () -> CommunityRules.searchQuery("가".repeat(51)),
                () -> CommunityRules.boardAndInstrument(null, null),
                () -> CommunityRules.boardAndInstrument(BoardType.INSTRUMENT, null),
                () -> CommunityRules.boardAndInstrument(BoardType.GENERAL, X),
                () -> CommunityRules.boardAndInstrument(BoardType.THESIS, X),
                () -> CommunityRules.reportDescription("가".repeat(1_001)));
        for (Runnable check : invalid) {
            assertThatThrownBy(check::run).isInstanceOf(DomainException.class);
        }
        CommunityRules.boardAndInstrument(BoardType.INSTRUMENT, X);
        CommunityRules.boardAndInstrument(BoardType.GENERAL, null);
    }
}
