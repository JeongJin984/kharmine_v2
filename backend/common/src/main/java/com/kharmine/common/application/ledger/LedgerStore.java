package com.kharmine.common.application.ledger;

import com.kharmine.common.domain.ledger.AssetAccountKind;
import com.kharmine.common.domain.ledger.AssetAccountStatus;
import com.kharmine.common.domain.ledger.EntryType;
import com.kharmine.common.domain.ledger.LedgerLine;
import com.kharmine.common.domain.ledger.SlotKind;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 계좌·종목·원장·보유 저장소. 구현은 persistence 패키지.
 * 사용자 자원을 찾는 메서드는 모두 소유자 조건을 쿼리에 포함한다(조회 후 메모리 필터 금지, ARCH 10장).
 */
public interface LedgerStore {

    record AccountRow(
            UUID id,
            UUID ownerUserId,
            String name,
            String institutionLabel,
            String memo,
            boolean tradeAffectsCashDefault,
            AssetAccountStatus status,
            AssetAccountKind kind,
            long ledgerGeneration,
            int version,
            Instant createdAt) {
    }

    record InstrumentRow(
            UUID id,
            String venueMic,
            String symbol,
            String currency,
            String assetType,
            String name,
            String isin,
            boolean fractionalAllowed) {
    }

    /** 거래 한 건의 특정 리비전. {@code createdAt}은 거래를 처음 입력한 시각, {@code revisedAt}은 이 리비전 시각. */
    record EntryRow(
            UUID entryId,
            UUID accountId,
            int version,
            boolean deleted,
            int revisionNo,
            LedgerLine line,
            Instant createdAt,
            Instant revisedAt) {
    }

    /** 보유 한 줄. 종목 슬롯이면 종목 정보가, 현금 슬롯이면 통화만 있다. */
    record HoldingRow(
            UUID assetSlotId,
            UUID accountId,
            SlotKind kind,
            UUID instrumentId,
            String symbol,
            String instrumentName,
            String venueMic,
            String currency,
            BigDecimal quantity,
            BigDecimal averageCost,
            LocalDate lastEntryDate) {
    }

    record EntryFilter(UUID accountId, UUID instrumentId, EntryType entryType, LocalDate fromInclusive,
            LocalDate toExclusive) {
    }

    /** keyset 위치: 거래일 DESC, 입력 시각 DESC, 거래 ID DESC (REST_API 1.7). */
    record EntryPosition(LocalDate tradeDate, Instant createdAt, UUID entryId) {
    }

    // --- 계좌 ---

    /** 같은 사용자의 계좌 수 변경을 직렬화하기 위해 사용자 행을 잠근다. */
    void lockOwner(UUID ownerUserId);

    int countActiveAccounts(UUID ownerUserId);

    void insertAccount(AccountRow account);

    Optional<AccountRow> findAccount(UUID accountId, UUID ownerUserId);

    /** 계좌 행을 잠그고 읽는다(SELECT … FOR UPDATE). 원장 변경 트랜잭션의 시작점이다 (ARCH 12.2). */
    Optional<AccountRow> lockAccount(UUID accountId, UUID ownerUserId);

    List<AccountRow> listAccounts(UUID ownerUserId, AssetAccountStatus status);

    /** 버전이 맞을 때만 바꾸고 버전을 올린다. 바뀌지 않았으면 false. */
    boolean updateAccount(AccountRow updated, int expectedVersion, Instant now);

    long bumpLedgerGeneration(UUID accountId);

    /** 계좌와 그 거래·리비전·슬롯·보유를 모두 지운다. */
    void deleteAccountWithLedger(UUID accountId);

    // --- 종목 ---

    Optional<InstrumentRow> findInstrument(UUID instrumentId);

    /** 표시용 이름 조회. 없는 ID는 결과에서 빠진다. */
    List<InstrumentRow> findInstruments(java.util.Collection<UUID> instrumentIds);

    List<InstrumentRow> searchInstruments(String market, String query, int limit);

    // --- 거래 ---

    void insertEntry(UUID entryId, UUID ownerUserId, UUID accountId, Instant now);

    void insertRevision(UUID revisionId, UUID entryId, int revisionNo, LedgerLine line, UUID createdBy, Instant now);

    /** 최신 리비전 포인터를 옮긴다. 버전이 맞을 때만. */
    boolean pointEntry(UUID entryId, UUID revisionId, boolean deleted, int expectedVersion, Instant now);

    Optional<EntryRow> findEntry(UUID entryId, UUID ownerUserId);

    /** 거래 행을 잠그고 읽는다(SELECT … FOR UPDATE). 정정·삭제 트랜잭션의 첫 문장이어야 한다. */
    Optional<EntryRow> lockEntry(UUID entryId, UUID ownerUserId);

    List<EntryRow> revisions(UUID entryId, UUID ownerUserId);

    /** 그 계좌·종목의 "최신 리비전이고 삭제되지 않은" 거래 내용. */
    List<LedgerLine> currentSecurityLines(UUID accountId, UUID instrumentId);

    /** 그 계좌·통화의 "최신 리비전이고 삭제되지 않은" 거래 내용(현금에 영향을 줄 수 있는 것 전부). */
    List<LedgerLine> currentCashLines(UUID accountId, String currency);

    /**
     * 그 시각까지 입력된 거래로 본 계좌의 원장(과거 평가용). 거래마다 그 시각 이전의 가장 최근 리비전을 쓰고,
     * 그 시각에 이미 삭제돼 있던 거래는 뺀다.
     */
    List<LedgerLine> linesAt(UUID accountId, Instant at);

    List<EntryRow> listEntries(UUID ownerUserId, EntryFilter filter, EntryPosition after, int limit);

    // --- 슬롯·보유 ---

    UUID ensureSlot(UUID ownerUserId, UUID accountId, SlotKind kind, UUID instrumentId, String currency, Instant now);

    void upsertHolding(
            UUID assetSlotId, BigDecimal quantity, BigDecimal averageCost, long ledgerGeneration,
            LocalDate lastEntryDate);

    /** 그 계좌의 모든 슬롯(보유 재생성용). */
    List<SlotRef> slotsOfAccount(UUID accountId);

    record SlotRef(UUID assetSlotId, SlotKind kind, UUID instrumentId, String currency) {
    }

    /** 보유 캐시의 현재 값(검증용). 없으면 비어 있다. */
    Optional<BigDecimal> cachedQuantity(UUID assetSlotId);

    /** {@code accountId}가 null이면 그 사용자의 전 계좌. */
    List<HoldingRow> holdings(UUID ownerUserId, UUID accountId);
}
