package com.kharmine.common.application.community;

import com.kharmine.common.domain.community.BadgeRules.BadgeCode;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** 라벨 공개 설정과 계산 결과 저장소 (DB 8장). 비중·금액·수량은 저장하지 않는다. */
public interface BadgeStore {

    record Preference(UUID userId, boolean enabled, int consentVersion, int version, Set<UUID> hiddenInstrumentIds) {
    }

    record SnapshotRow(
            UUID userId, UUID instrumentId, BadgeCode code, Instant calculatedAt, Instant validUntil,
            int consentVersion, long ledgerGeneration, PriceSource priceSource) {
    }

    /** 응답 시점 재검사에 필요한 사용자 상태. */
    record UserState(boolean accountActive, long ledgerGeneration) {
    }

    Optional<Preference> findPreference(UUID userId);

    /** SELECT … FOR UPDATE. 없으면 기본값(꺼짐) 행을 만들고 잠근다. */
    Preference lockPreference(UUID userId, Instant now);

    boolean updatePreference(UUID userId, boolean enabled, int consentVersion, int expectedVersion);

    void replaceHiddenInstruments(UUID userId, Collection<UUID> instrumentIds);

    void replaceSnapshots(UUID userId, List<SnapshotRow> snapshots, UUID... ids);

    void deleteSnapshots(UUID userId);

    List<SnapshotRow> snapshots(Collection<UUID> userIds, Collection<UUID> instrumentIds);

    Map<UUID, Preference> preferences(Collection<UUID> userIds);

    /** 계정이 정상(ACTIVE)인지와, 활성 계좌들의 원장 generation 합. 계좌가 보관·삭제되면 값이 달라진다. */
    Map<UUID, UserState> userStates(Collection<UUID> userIds);

    /** 그 종목을 활성 계좌에 가진 사용자 중 라벨 공개를 켠 사람(시세 갱신 뒤 다시 계산할 대상). */
    Set<UUID> enabledUsersHolding(Collection<UUID> instrumentIds, Collection<String> currencies);
}
