package com.kharmine.core.seed;

import com.kharmine.common.application.identity.UserAccountStore;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.application.ledger.LedgerStore.HoldingRow;
import com.kharmine.common.application.portfolio.PlanService;
import com.kharmine.common.application.portfolio.PlanService.DraftInput;
import com.kharmine.common.application.portfolio.PlanService.DraftView;
import com.kharmine.common.application.portfolio.PortfolioService;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioRow;
import com.kharmine.common.application.report.ReportService;
import com.kharmine.common.application.report.ReportService.Template;
import com.kharmine.common.application.report.ReportStore.DraftRow;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.identity.EmailAddress;
import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.portfolio.PlanTargets.Target;
import com.kharmine.common.domain.portfolio.TargetKey;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 데모 사용자 A의 포트폴리오 (TEST 3장 fixture): 슬롯 4개 배정, 목표 X40/Y30/Z20/현금10, 허용 3%p.
 * 시세를 받으면 총액 10,000,000, 현재 45/25/20/10, 이탈 +5/−5/0/0이 된다.
 *
 * <p>모두 common의 유스케이스로 넣는다(배정·계획 버전의 불변조건을 그대로 지난다). 사용자 A에게 포트폴리오가
 * 하나라도 있으면 아무것도 하지 않는다. 리포트 저장소에 닿지 못하면 초안까지만 만들고 발행은 건너뛴다.
 */
@Component
@Profile(SeedConfiguration.PROFILE)
@Order(40)
class DemoPortfolioSeeder implements DevSeeder {

    private static final Logger log = LoggerFactory.getLogger(DemoPortfolioSeeder.class);

    private static final String THESIS = """
            ## 투자 목적

            가상 종목으로 만든 **데모 계획**입니다. 실제 종목·실제 시세가 아닙니다.

            ## 핵심 가설

            - X는 성장, Y는 안정, Z는 분산 역할을 맡는다.
            - 현금 10%는 다음 점검 때까지 남겨 둔다.

            ## 종목별 편입 이유와 목표 비중의 근거

            목표 비중 표는 이 계획 버전에 저장된 값으로 자동으로 들어갑니다.

            ## 가설이 틀렸다고 판단할 조건

            어느 종목이든 허용 이탈폭(±3%p)을 두 번 연속 넘으면 다시 본다.

            ## 다음 점검일

            다음 분기 첫 주.
            """;

    private final UserAccountStore users;
    private final LedgerService ledger;
    private final PortfolioService portfolios;
    private final PlanService plans;
    private final ReportService reports;

    DemoPortfolioSeeder(
            UserAccountStore users, LedgerService ledger, PortfolioService portfolios, PlanService plans,
            ReportService reports) {
        this.users = users;
        this.ledger = ledger;
        this.portfolios = portfolios;
        this.plans = plans;
        this.reports = reports;
    }

    @Override
    public String name() {
        return "demo portfolio for user A";
    }

    @Override
    public void seed() {
        UUID userA = users.findByEmailNormalized(EmailAddress.parse(DemoUsersSeeder.USER_A_EMAIL).normalized())
                .map(account -> account.id())
                .orElse(null);
        if (userA == null) {
            log.info("Demo user A does not exist. Demo portfolio was not created.");
            return;
        }
        if (!portfolios.list(userA).isEmpty()) {
            log.info("Demo user A already has portfolios. Demo portfolio left unchanged.");
            return;
        }
        List<HoldingRow> holdings = ledger.holdings(userA, null);
        List<UUID> slots = new ArrayList<>();
        List<Target> targets = new ArrayList<>();
        for (HoldingRow holding : holdings) {
            if (holding.kind() == SlotKind.SECURITY) {
                String weight = switch (holding.symbol()) {
                    case "KHX" -> "40";
                    case "KHY" -> "30";
                    case "KHZ" -> "20";
                    default -> null;
                };
                if (weight != null) {
                    slots.add(holding.assetSlotId());
                    targets.add(new Target(TargetKey.security(holding.instrumentId()), new BigDecimal(weight), null));
                }
            } else if (holding.quantity().signum() > 0 && "KRW".equals(holding.currency())) {
                // 현금이 남은 계좌(계좌2)의 현금 슬롯만 배정한다.
                slots.add(holding.assetSlotId());
            }
        }
        if (targets.size() != 3 || slots.size() != 4) {
            log.info("Demo ledger is not in its initial shape. Demo portfolio was not created.");
            return;
        }
        targets.add(new Target(TargetKey.cash("KRW"), new BigDecimal("10"), null));

        PortfolioRow portfolio = portfolios.create(userA, "장기 성장 (데모)", "가상 종목으로 만든 데모 포트폴리오");
        portfolios.allocate(userA, portfolio.id(), slots);
        DraftView draft = plans.draft(userA, portfolio.id());
        DraftView saved = plans.saveDraft(
                userA, portfolio.id(), draft.draft().version(),
                new DraftInput(null, targets, new BigDecimal("3"), "데모 투자 논리", "가상 종목 X·Y·Z와 현금으로 만든 예시 계획",
                        THESIS, null));

        UUID reportId = reports.create(userA, portfolio.id(), Template.ANALYSIS, List.of("분석", "데모"), List.of());
        DraftRow reportDraft = reports.draft(userA, reportId);
        DraftRow reportSaved = reports.saveDraft(
                userA, reportId, reportDraft.version(),
                new ReportService.DraftInput(
                        null, "가상종목 X 분석 (데모)", "추가 리포트 예시",
                        reportDraft.bodyMarkdown() + "\n데모용으로 만든 예시 리포트입니다.\n"));
        try {
            plans.publish(userA, portfolio.id(), saved.draft().version());
            reports.publish(userA, reportId, reportSaved.version());
            log.info("Demo portfolio created for user A. allocations=4 planVersions=1 reports=1");
        } catch (DomainException e) {
            if (e.code() != ErrorCode.REPORT_STORAGE_UNAVAILABLE) {
                throw e;
            }
            // 저장소 없이도 나머지는 쓸 수 있다. 화면에서 직접 발행하면 된다.
            log.warn("Report storage is unavailable. Demo plan and report were left as drafts.");
        }
    }
}
