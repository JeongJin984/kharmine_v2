package com.kharmine.common.application.marketdata;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 시세 현황·종목 매핑 화면 (admin SPEC A10). 사용자별 보유·금액, 보유자 수처럼 개인을 추정할 수 있는 수치는 읽지 않는다.
 * 시세 키·토큰은 DB에 없다. 구현은 persistence 패키지.
 */
public interface MarketDataAdminStore {

    record ProviderStatus(UUID id, String code, String mode, Instant lastSuccessAt, Instant lastFailureAt) {
    }

    /** {@code since} 이후의 시세 작업 시도 합계(종목 수 기준). */
    record FetchTotals(int target, int success, int failed, int skipped) {
    }

    record RefreshStats(int requests, int queuedTasks, Instant oldestQueuedAt) {
    }

    record StaleRow(
            UUID instrumentId, String venueMic, String symbol, String name, Instant priceAsOf, Instant lastSuccessAt,
            Instant lastFailureAt, String mappingStatus) {
    }

    record UnmappedRow(
            UUID issueId, String issueType, UUID instrumentId, String venueMic, String symbol, String name,
            String providerInstrumentId, String candidatesJson, Instant createdAt) {
    }

    record ResolvedRow(
            String status, UUID instrumentId, String symbol, String providerInstrumentId, String resolverNickname,
            Instant resolvedAt) {
    }

    ProviderStatus activeProvider();

    FetchTotals fetchTotals(Instant since);

    RefreshStats refreshStats(Instant since);

    /** {@code since} 이후 시세 작업 시도의 오류 코드별 건수(제공자 오류·임대 상실 등). */
    Map<String, Integer> errorCounts(Instant since);

    /** 마지막 오류 코드가 {@code code}인 시세 작업 시도가 {@code since} 이후에 있는지(예: 운영자 키 인증 실패). */
    Optional<Instant> lastErrorAt(String code, Instant since);

    /** 기준시각이 {@code staleBefore}보다 오래됐거나 마지막 성공 뒤에 실패한 종목, 그리고 보유 중인데 가격이 없는 종목. */
    List<StaleRow> stale(Instant staleBefore, int limit);

    /** 열린 매핑 문제 + 보유 중인데 현재 제공자 코드가 없는 종목(아직 문제로 열리지 않은 것). */
    List<UnmappedRow> unmapped(UUID providerId, int limit);

    List<ResolvedRow> recentlyResolved(UUID providerId, int limit);

    Optional<UUID> instrumentExists(UUID instrumentId);

    /** 그 제공자 코드가 지금 다른 종목에 연결돼 있으면 그 종목 ID. */
    Optional<UUID> instrumentMappedTo(UUID providerId, String providerInstrumentId);

    Optional<String> currentProviderCode(UUID providerId, UUID instrumentId);

    /** 지금 연결을 끝내고(valid_to) 새 연결을 시작한다. */
    void remap(UUID providerId, UUID instrumentId, String providerInstrumentId, Instant now);

    /**
     * 그 종목의 열린 문제를 닫는다. 열린 문제가 없으면 처리 기록용으로 닫힌 행을 하나 만든다.
     *
     * @param status MAPPED 또는 UNSUPPORTED
     */
    void resolve(UUID providerId, UUID instrumentId, String providerInstrumentId, String status, UUID resolverUserId,
            UUID newIssueId, Instant now);
}
