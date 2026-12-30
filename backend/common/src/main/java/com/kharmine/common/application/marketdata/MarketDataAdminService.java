package com.kharmine.common.application.marketdata;

import com.kharmine.common.application.admin.OperatorGuard;
import com.kharmine.common.application.iam.AuditLog;
import com.kharmine.common.application.marketdata.MarketDataAdminStore.FetchTotals;
import com.kharmine.common.application.marketdata.MarketDataAdminStore.ProviderStatus;
import com.kharmine.common.application.marketdata.MarketDataAdminStore.RefreshStats;
import com.kharmine.common.application.marketdata.MarketDataAdminStore.ResolvedRow;
import com.kharmine.common.application.marketdata.MarketDataAdminStore.StaleRow;
import com.kharmine.common.application.marketdata.MarketDataAdminStore.UnmappedRow;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.domain.valuation.AssetValuation;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 시세 현황과 종목 매핑 수동 처리 (admin SPEC A10). 보기는 {@code batch:read}(화면 접근 규칙), 매핑 처리는
 * {@code batch:configure} + 사유(+ 화면 재인증). 이름 유사도로 자동 연결하지 않는다. 키·토큰·사용자 금액은 다루지 않는다.
 */
@Service
public class MarketDataAdminService {

    public static final int LIST_LIMIT = 200;
    private static final ZoneId OPERATIONS_ZONE = ZoneId.of("Asia/Seoul");
    private static final Pattern PROVIDER_CODE = Pattern.compile("[A-Za-z0-9._:\\-]{1,64}");

    public enum MappingAction {
        MAP,
        UNSUPPORTED
    }

    /** 현황 요약. 오늘은 서울 기준 0시부터, 오류는 최근 24시간. */
    public record Status(
            ProviderStatus provider,
            Instant todayStartedAt,
            FetchTotals today,
            RefreshStats refresh,
            Map<String, Integer> errorsLast24h,
            Instant authFailureAt,
            int staleCount,
            int unmappedCount) {
    }

    private final MarketDataAdminStore store;
    private final OperatorGuard guard;
    private final AuditLog audit;
    private final Ids ids;
    private final Clock clock;

    public MarketDataAdminService(
            MarketDataAdminStore store, OperatorGuard guard, AuditLog audit, Ids ids, Clock clock) {
        this.store = store;
        this.guard = guard;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Status status() {
        Instant now = clock.instant();
        Instant todayStart = now.atZone(OPERATIONS_ZONE).toLocalDate().atStartOfDay(OPERATIONS_ZONE).toInstant();
        Instant dayAgo = now.minus(Duration.ofHours(24));
        ProviderStatus provider = store.activeProvider();
        return new Status(
                provider,
                todayStart,
                store.fetchTotals(todayStart),
                store.refreshStats(todayStart),
                store.errorCounts(dayAgo),
                store.lastErrorAt("PROVIDER_AUTH_FAILED", dayAgo).orElse(null),
                store.stale(staleBefore(now), LIST_LIMIT).size(),
                store.unmapped(provider.id(), LIST_LIMIT).size());
    }

    @Transactional(readOnly = true)
    public List<StaleRow> stale() {
        return store.stale(staleBefore(clock.instant()), LIST_LIMIT);
    }

    @Transactional(readOnly = true)
    public List<UnmappedRow> unmapped() {
        return store.unmapped(store.activeProvider().id(), LIST_LIMIT);
    }

    @Transactional(readOnly = true)
    public List<ResolvedRow> recentlyResolved() {
        return store.recentlyResolved(store.activeProvider().id(), 20);
    }

    /**
     * 종목을 현재 제공자의 코드에 연결하거나 "이 제공자에서 지원 안 함"으로 표시한다. 지원 안 함으로 표시한 종목은
     * 평가에서 그 종목만 빠진다(CORE 9). 처리 사유는 감사 로그에 남는다.
     */
    @Transactional
    public void resolveMapping(
            UUID actorId, UUID instrumentId, MappingAction action, String providerInstrumentId, String reason,
            String requestId) {
        guard.require(actorId, Permissions.BATCH_CONFIGURE);
        String why = OperatorGuard.reason(reason);
        if (action == null) {
            throw invalid("처리 방법을 고르세요.", "action");
        }
        store.instrumentExists(instrumentId).orElseThrow(OperatorGuard::notFound);
        ProviderStatus provider = store.activeProvider();
        Optional<String> before = store.currentProviderCode(provider.id(), instrumentId);
        Instant now = clock.instant();
        Map<String, Object> after = new HashMap<>();
        after.put("provider", provider.code());
        if (action == MappingAction.MAP) {
            String code = providerInstrumentId == null ? "" : providerInstrumentId.strip();
            if (!PROVIDER_CODE.matcher(code).matches()) {
                throw invalid("제공자 종목 코드는 영문·숫자·._:- 1~64자입니다.", "providerInstrumentId");
            }
            Optional<UUID> taken = store.instrumentMappedTo(provider.id(), code);
            if (taken.isPresent() && !taken.get().equals(instrumentId)) {
                throw invalid("그 제공자 코드는 이미 다른 종목에 연결돼 있습니다. 그 종목의 연결을 먼저 정리하세요.",
                        "providerInstrumentId");
            }
            store.remap(provider.id(), instrumentId, code, now);
            store.resolve(provider.id(), instrumentId, code, "MAPPED", actorId, ids.next(), now);
            after.put("status", "MAPPED");
            after.put("providerInstrumentId", code);
        } else {
            store.resolve(provider.id(), instrumentId, null, "UNSUPPORTED", actorId, ids.next(), now);
            after.put("status", "UNSUPPORTED");
        }
        Map<String, Object> previous = new HashMap<>();
        previous.put("providerInstrumentId", before.orElse(null));
        audit.operatorSuccess(actorId, "MARKET_DATA_MAPPING_" + action.name(), "INSTRUMENT", instrumentId.toString(), why,
                requestId, previous, after);
    }

    private static Instant staleBefore(Instant now) {
        return now.minus(AssetValuation.FRESH_WINDOW);
    }

    private static DomainException invalid(String message, String field) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }
}
