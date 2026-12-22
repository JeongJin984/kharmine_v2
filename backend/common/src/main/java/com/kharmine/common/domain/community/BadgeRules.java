package com.kharmine.common.domain.community;

import com.kharmine.common.domain.numeric.DecimalPolicy;
import com.kharmine.common.domain.valuation.AssetValuation.CalculationStatus;
import com.kharmine.common.domain.valuation.AssetValuation.Freshness;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 보유 라벨 규칙 (SPEC 10장). 순수 계산이다.
 *
 * <ul>
 *   <li>라벨은 <b>사용자가 입력한 기록</b>에 근거한다. 서비스가 보유를 확인하지 않는다. 문구에 "인증"·"확인" 같은 말을 쓰지 않는다.</li>
 *   <li>보유 중: 그 종목의 원장 수량 합(활성 계좌) &gt; 0.</li>
 *   <li>고비중: 종목 평가액 / 전체 자산 총액 ≥ 20%. 분모는 활성 계좌의 종목·현금 전체(미배정 포함)다.
 *       전체 범위가 COMPLETE·FRESH이고 제외된 종목이 없을 때만 낸다. 아니면 보류한다(틀린 라벨보다 없는 편이 낫다).</li>
 *   <li>결과에는 비중·금액·수량을 담지 않는다.</li>
 * </ul>
 */
public final class BadgeRules {

    public enum BadgeCode {
        HOLDING_DECLARED("보유 중(본인 입력)"),
        HIGH_WEIGHT_DECLARED("고비중(본인 입력 기준)");

        private final String text;

        BadgeCode(String text) {
            this.text = text;
        }

        /** 화면에 그대로 쓰는 문구. */
        public String text() {
            return text;
        }
    }

    /** 변경 가능한 제품 정책 (SPEC 10장). */
    public static final BigDecimal HIGH_WEIGHT_THRESHOLD = new BigDecimal("0.20");
    /** 계산한 라벨을 보여 줄 수 있는 기간. 시세 최신성 기준(36시간)과 같게 둔다(ADR 0012). */
    public static final Duration VALIDITY = Duration.ofHours(36);
    public static final String TOOLTIP = "본인 입력 기준, 확인되지 않음";
    public static final String DEMO_MARK = "데모";

    /** 종목 하나의 보유 합(활성 계좌 전체). {@code valueKrw}는 평가할 수 없으면 null. */
    public record InstrumentHolding(UUID instrumentId, BigDecimal quantity, BigDecimal valueKrw) {
    }

    /** 사용자의 활성 계좌 전체(종목 + 현금, 미배정 포함)의 평가 요약. */
    public record Overall(
            BigDecimal totalValueKrw, CalculationStatus status, Freshness freshness, PriceSource priceSource,
            boolean hasExcludedInstrument) {
    }

    public record Badge(UUID instrumentId, BadgeCode code, PriceSource priceSource) {
    }

    private BadgeRules() {
    }

    public static List<Badge> evaluate(List<InstrumentHolding> holdings, Overall overall) {
        // 같은 종목이 여러 계좌에 있으면 합쳐서 본다.
        Map<UUID, BigDecimal[]> byInstrument = new TreeMap<>();
        for (InstrumentHolding holding : holdings) {
            BigDecimal[] sums = byInstrument.computeIfAbsent(
                    holding.instrumentId(), key -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
            sums[0] = sums[0].add(holding.quantity());
            sums[1] = holding.valueKrw() == null || sums[1] == null ? null : sums[1].add(holding.valueKrw());
        }
        boolean weightsReliable = overall.status() == CalculationStatus.COMPLETE
                && overall.freshness() == Freshness.FRESH
                && !overall.hasExcludedInstrument()
                && overall.totalValueKrw() != null
                && overall.totalValueKrw().signum() > 0;

        List<Badge> badges = new ArrayList<>();
        for (Map.Entry<UUID, BigDecimal[]> entry : byInstrument.entrySet()) {
            BigDecimal quantity = entry.getValue()[0];
            BigDecimal value = entry.getValue()[1];
            if (quantity.signum() <= 0) {
                continue;
            }
            // 보유 중은 가격이 없어도 된다(수량만 본다).
            badges.add(new Badge(entry.getKey(), BadgeCode.HOLDING_DECLARED, null));
            if (weightsReliable && value != null) {
                BigDecimal weight = DecimalPolicy.divide(value, overall.totalValueKrw());
                if (weight.compareTo(HIGH_WEIGHT_THRESHOLD) >= 0) {
                    badges.add(new Badge(entry.getKey(), BadgeCode.HIGH_WEIGHT_DECLARED, overall.priceSource()));
                }
            }
        }
        return badges;
    }

    /**
     * 응답 시점의 재검사 (INV-12): 동의가 켜져 있고, 그 동의 버전으로 계산했고, 그 종목을 숨기지 않았고,
     * 만료되지 않았고, 계산 뒤 원장이 바뀌지 않았고, 계정이 정상일 때만 보여 준다.
     */
    public static boolean visible(
            boolean accountActive, boolean consentEnabled, int currentConsentVersion, int snapshotConsentVersion,
            boolean instrumentHidden, Instant validUntil, long currentLedgerGeneration, long snapshotLedgerGeneration,
            Instant now) {
        return accountActive
                && consentEnabled
                && currentConsentVersion == snapshotConsentVersion
                && !instrumentHidden
                && now.isBefore(validUntil)
                && currentLedgerGeneration == snapshotLedgerGeneration;
    }

    /** 모의 시세로 계산한 고비중 라벨에는 "데모"를 붙인다. 보유 중 라벨은 시세를 쓰지 않는다. */
    public static boolean demo(BadgeCode code, PriceSource priceSource) {
        return code == BadgeCode.HIGH_WEIGHT_DECLARED && priceSource != PriceSource.LIVE;
    }
}
