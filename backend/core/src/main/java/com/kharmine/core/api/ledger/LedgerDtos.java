package com.kharmine.core.api.ledger;

import com.kharmine.common.application.ledger.LedgerService.TransactionInput;
import com.kharmine.common.application.ledger.LedgerStore.AccountRow;
import com.kharmine.common.application.ledger.LedgerStore.EntryRow;
import com.kharmine.common.application.ledger.LedgerStore.HoldingRow;
import com.kharmine.common.application.ledger.LedgerStore.InstrumentRow;
import com.kharmine.common.application.portfolio.AllocationShares.Destination;
import com.kharmine.common.application.portfolio.AllocationShares.Impact;
import com.kharmine.common.application.portfolio.AllocationShares.Reduction;
import com.kharmine.common.domain.ledger.AssetAccountKind;
import com.kharmine.common.domain.ledger.AssetAccountStatus;
import com.kharmine.common.domain.ledger.EntryType;
import com.kharmine.common.domain.ledger.LedgerLine;
import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.core.api.ApiSupport;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 계좌·거래 API의 요청·응답 형식 (REST_API 2.2). 금액·수량은 Decimal 문자열이고, 엔티티를 그대로 내보내지 않는다.
 * 응답에 소유자 ID를 넣지 않는다(항상 요청한 본인의 자원이다).
 */
final class LedgerDtos {

    private LedgerDtos() {
    }

    record AccountRequest(String name, String institutionLabel, String memo, Boolean tradeAffectsCashDefault) {
    }

    /** kind: REAL은 증권사에서 불러온 실물 계좌, VIRTUAL는 직접 만든 가상 계좌. */
    record AccountResponse(
            UUID id,
            String name,
            String institutionLabel,
            String memo,
            boolean tradeAffectsCashDefault,
            AssetAccountStatus status,
            AssetAccountKind kind,
            int version,
            Instant createdAt) {

        static AccountResponse of(AccountRow account) {
            return new AccountResponse(
                    account.id(), account.name(), account.institutionLabel(), account.memo(),
                    account.tradeAffectsCashDefault(), account.status(), account.kind(), account.version(), account.createdAt());
        }
    }

    record HoldingResponse(
            UUID assetSlotId,
            UUID accountId,
            SlotKind kind,
            UUID instrumentId,
            String symbol,
            String instrumentName,
            String market,
            String currency,
            String quantity,
            String averageCost,
            LocalDate lastEntryDate) {

        static HoldingResponse of(HoldingRow holding) {
            return new HoldingResponse(
                    holding.assetSlotId(), holding.accountId(), holding.kind(), holding.instrumentId(),
                    holding.symbol(), holding.instrumentName(), holding.venueMic(), holding.currency(),
                    ApiSupport.decimal(holding.quantity()), ApiSupport.decimal(holding.averageCost()),
                    holding.lastEntryDate());
        }
    }

    record AccountDetailResponse(AccountResponse account, List<HoldingResponse> holdings, LocalDate lastEntryDate) {
    }

    record InstrumentResponse(
            UUID id, String market, String symbol, String name, String currency, String assetType,
            boolean fractionalAllowed) {

        static InstrumentResponse of(InstrumentRow instrument) {
            return new InstrumentResponse(
                    instrument.id(), instrument.venueMic(), instrument.symbol(), instrument.name(),
                    instrument.currency(), instrument.assetType(), instrument.fractionalAllowed());
        }
    }

    /** 나눠 배정한 자산이 줄 때 어느 배정에서 얼마를 줄일지. 새 거래와 미리보기에만 쓴다. */
    record ReductionRequest(String allocationId, String quantity) {
    }

    /** 거래 입력·정정·미리보기 요청. 숫자는 Decimal 문자열. depositShortfall은 새 매수에만, portfolio*·fixWholeAllocation은 새 매수·입금에만 쓴다. */
    record TransactionRequest(
            String accountId,
            String entryType,
            String tradeDate,
            String instrumentId,
            String currency,
            String quantity,
            String unitPrice,
            String feeAmount,
            String taxAmount,
            String cashAmount,
            Boolean affectsCash,
            Boolean depositShortfall,
            List<ReductionRequest> allocationReductions,
            String portfolioId,
            String portfolioQuantity,
            String portfolioRestAccountId,
            Boolean fixWholeAllocation,
            String adjustmentTarget,
            String note) {

        List<Reduction> reductions() {
            return allocationReductions == null ? List.of() : allocationReductions.stream()
                    .map(reduction -> new Reduction(
                            ApiSupport.uuid(reduction.allocationId(), "allocationReductions"),
                            ApiSupport.decimal(reduction.quantity(), "allocationReductions")))
                    .toList();
        }

        Destination destination() {
            UUID target = ApiSupport.uuid(portfolioId, "portfolioId");
            return target == null ? null : new Destination(
                    target, ApiSupport.decimal(portfolioQuantity, "portfolioQuantity"),
                    ApiSupport.uuid(portfolioRestAccountId, "portfolioRestAccountId"), Boolean.TRUE.equals(fixWholeAllocation));
        }

        TransactionInput toInput() {
            LedgerLine line = new LedgerLine(
                    ApiSupport.enumValue(EntryType.class, entryType, "entryType"),
                    ApiSupport.date(tradeDate, "tradeDate"),
                    ApiSupport.uuid(instrumentId, "instrumentId"),
                    currency == null ? null : currency.strip(),
                    ApiSupport.decimal(quantity, "quantity"),
                    ApiSupport.decimal(unitPrice, "unitPrice"),
                    ApiSupport.decimal(feeAmount, "feeAmount"),
                    ApiSupport.decimal(taxAmount, "taxAmount"),
                    ApiSupport.decimal(cashAmount, "cashAmount"),
                    false,
                    ApiSupport.decimal(adjustmentTarget, "adjustmentTarget"),
                    note);
            return new TransactionInput(ApiSupport.uuid(accountId, "accountId"), line, affectsCash);
        }
    }

    record TransactionResponse(
            UUID entryId,
            UUID accountId,
            int revisionNo,
            boolean deleted,
            int version,
            EntryType entryType,
            LocalDate tradeDate,
            UUID instrumentId,
            String symbol,
            String instrumentName,
            String currency,
            String quantity,
            String unitPrice,
            String feeAmount,
            String taxAmount,
            String cashAmount,
            boolean affectsCash,
            String adjustmentTarget,
            String note,
            Instant createdAt,
            Instant revisedAt) {

        static TransactionResponse of(EntryRow entry, Map<UUID, InstrumentRow> instruments) {
            InstrumentRow instrument = instruments.get(entry.line().instrumentId());
            LedgerLine line = entry.line();
            return new TransactionResponse(
                    entry.entryId(), entry.accountId(), entry.revisionNo(), entry.deleted(), entry.version(),
                    line.type(), line.tradeDate(), line.instrumentId(),
                    instrument == null ? null : instrument.symbol(), instrument == null ? null : instrument.name(),
                    line.currency(),
                    ApiSupport.decimal(line.quantity()), ApiSupport.decimal(line.unitPrice()),
                    ApiSupport.decimal(line.feeAmount()), ApiSupport.decimal(line.taxAmount()),
                    ApiSupport.decimal(line.cashAmount()), line.affectsCash(),
                    ApiSupport.decimal(line.adjustmentTarget()), line.note(), entry.createdAt(), entry.revisedAt());
        }
    }

    /** 거래 입력·정정·삭제 응답: 변경된 보유 요약과 재계산 작업 ID(대상 포트폴리오가 없으면 null). */
    record TransactionWriteResponse(
            TransactionResponse transaction, List<HoldingResponse> changedHoldings, UUID recalculationJobId) {
    }

    record PreviewResponse(
            String resultingQuantity, String resultingCash, String cashCurrency, String tradeAmount,
            String cashShortfall, String cashNeededKrw, String fxRate, Instant fxRateAsOf,
            List<ImpactResponse> allocationImpacts) {
    }

    record ImpactAllocation(UUID allocationId, UUID portfolioId, String portfolioName, String quantity) {
    }

    /** 이 거래로 줄어드는, 나눠 배정된 자산. remainingReduction이 0이어야 저장할 수 있다. */
    record ImpactResponse(
            UUID assetSlotId, SlotKind kind, String unallocatedQuantity, String decrease, String remainingReduction,
            List<ImpactAllocation> allocations) {

        static ImpactResponse of(Impact impact) {
            return new ImpactResponse(
                    impact.assetSlotId(), impact.kind(), ApiSupport.decimal(impact.unallocated()),
                    ApiSupport.decimal(impact.decrease()), ApiSupport.decimal(impact.remainingReduction()),
                    impact.allocations().stream()
                            .map(row -> new ImpactAllocation(
                                    row.allocationId(), row.portfolioId(), row.portfolioName(),
                                    ApiSupport.decimal(row.quantity())))
                            .toList());
        }
    }
}
