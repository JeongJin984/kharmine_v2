package com.kharmine.common.application.community;

import com.kharmine.common.application.community.BadgeStore.Preference;
import com.kharmine.common.application.community.BadgeStore.SnapshotRow;
import com.kharmine.common.application.community.BadgeStore.UserState;
import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.jobs.JobQueue.ExecutionMode;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.JobQueue.NewRequest;
import com.kharmine.common.application.jobs.JobQueue.NewTask;
import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import com.kharmine.common.application.ledger.LedgerStore;
import com.kharmine.common.application.marketdata.AssetQueryService;
import com.kharmine.common.application.marketdata.AssetQueryService.AssetRow;
import com.kharmine.common.application.marketdata.AssetQueryService.Assets;
import com.kharmine.common.application.marketdata.AssetQueryService.Filter;
import com.kharmine.common.application.portfolio.SnapshotStore;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.community.BadgeRules;
import com.kharmine.common.domain.community.BadgeRules.Badge;
import com.kharmine.common.domain.community.BadgeRules.BadgeCode;
import com.kharmine.common.domain.community.BadgeRules.InstrumentHolding;
import com.kharmine.common.domain.community.BadgeRules.Overall;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.ledger.SlotKind;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 보유 라벨 (SPEC 10장). 라벨은 사용자가 입력한 기록으로 계산하며 서비스가 보유를 확인하지 않는다.
 *
 * <ul>
 *   <li>공개는 기본 꺼짐이다. 설정이 바뀌면 동의 버전이 올라 이전에 계산한 라벨은 모두 무효가 된다.</li>
 *   <li>계산 결과에는 비중·금액·수량이 없다. 저장된 보유·가격만 읽는다(제공자를 부르지 않는다).</li>
 *   <li>보여 줄 때마다 동의·숨김·만료·원장 변경·계정 상태를 다시 검사한다(INV-12).</li>
 * </ul>
 */
@Service
public class BadgeService {

    public static final int MAX_HIDDEN_INSTRUMENTS = 500;

    /** 화면에 내는 라벨. 문구는 고정이고 비중·금액·수량은 없다. */
    public record BadgeView(BadgeCode code, String text, String tooltip, Instant calculatedAt, boolean demo) {
    }

    /** (작성자, 종목) 쌍. */
    public record Subject(UUID userId, UUID instrumentId) {
    }

    private final BadgeStore store;
    private final AssetQueryService assets;
    private final SnapshotStore valuationInputs;
    private final LedgerStore ledger;
    private final JobQueue queue;
    private final Ids ids;
    private final Clock clock;

    public BadgeService(
            BadgeStore store, AssetQueryService assets, SnapshotStore valuationInputs, LedgerStore ledger,
            JobQueue queue, Ids ids, Clock clock) {
        this.store = store;
        this.assets = assets;
        this.valuationInputs = valuationInputs;
        this.ledger = ledger;
        this.queue = queue;
        this.ids = ids;
        this.clock = clock;
    }

    // --- 설정 ---

    @Transactional(readOnly = true)
    public Preference preference(UUID userId) {
        return store.findPreference(userId).orElseGet(() -> new Preference(userId, false, 0, 0, Set.of()));
    }

    /** 전역 공개 여부와 종목별 숨김을 통째로 바꾼다. 켜면 바로 계산하고, 끄면 바로 지운다. */
    @Transactional
    public Preference updatePreference(
            UUID userId, int expectedVersion, boolean enabled, Collection<UUID> hiddenInstrumentIds) {
        Set<UUID> hidden = new LinkedHashSet<>(hiddenInstrumentIds == null ? List.of() : hiddenInstrumentIds);
        if (hidden.size() > MAX_HIDDEN_INSTRUMENTS) {
            throw invalid("hiddenInstrumentIds", "숨길 종목은 " + MAX_HIDDEN_INSTRUMENTS + "개까지 고를 수 있습니다.");
        }
        for (UUID instrumentId : hidden) {
            if (instrumentId == null || ledger.findInstrument(instrumentId).isEmpty()) {
                throw invalid("hiddenInstrumentIds", "카탈로그에 없는 종목입니다.");
            }
        }
        Preference current = store.lockPreference(userId, clock.instant());
        if (current.version() != expectedVersion) {
            throw new DomainException(
                    ErrorCode.VERSION_CONFLICT, "다른 곳에서 먼저 바뀌었습니다. 최신 내용을 확인한 뒤 다시 시도해 주세요.");
        }
        // 어떤 변경이든 동의 버전을 올린다. 이전 버전으로 계산한 라벨은 응답 시점 검사에서 걸러진다.
        int consentVersion = current.consentVersion() + 1;
        if (!store.updatePreference(userId, enabled, consentVersion, expectedVersion)) {
            throw new DomainException(
                    ErrorCode.VERSION_CONFLICT, "다른 곳에서 먼저 바뀌었습니다. 최신 내용을 확인한 뒤 다시 시도해 주세요.");
        }
        store.replaceHiddenInstruments(userId, hidden);
        rebuild(userId);
        return store.findPreference(userId).orElseThrow();
    }

    // --- 계산 ---

    /**
     * 그 사용자의 라벨을 다시 계산한다. 공개가 꺼져 있으면 남은 결과를 지운다.
     *
     * @return 저장한 라벨 수
     */
    @Transactional
    public int rebuild(UUID userId) {
        Preference preference = preference(userId);
        if (!preference.enabled()) {
            store.deleteSnapshots(userId);
            return 0;
        }
        // 분모: 활성 계좌의 종목·현금 전체(미배정 포함). 포트폴리오 배정과 무관하다.
        Assets all = assets.assets(userId, new Filter(null, null, null, null, null, null));
        List<InstrumentHolding> holdings = new ArrayList<>();
        Set<UUID> instruments = new TreeSet<>();
        for (AssetRow row : all.rows()) {
            if (row.holding().kind() == SlotKind.SECURITY) {
                holdings.add(new InstrumentHolding(
                        row.holding().instrumentId(), row.holding().quantity(), row.valuation().valueKrw()));
                instruments.add(row.holding().instrumentId());
            }
        }
        Overall overall = new Overall(
                all.unfilteredSummary().totalValueKrw(), all.unfilteredSummary().status(),
                all.unfilteredSummary().freshness(), all.unfilteredSummary().priceSource(),
                !valuationInputs.unsupportedInstruments(instruments).isEmpty());

        Instant now = clock.instant();
        long generation = store.userStates(List.of(userId)).get(userId).ledgerGeneration();
        List<SnapshotRow> rows = new ArrayList<>();
        for (Badge badge : BadgeRules.evaluate(holdings, overall)) {
            rows.add(new SnapshotRow(
                    userId, badge.instrumentId(), badge.code(), now, now.plus(BadgeRules.VALIDITY),
                    preference.consentVersion(), generation, badge.priceSource()));
        }
        UUID[] rowIds = new UUID[rows.size()];
        for (int i = 0; i < rowIds.length; i++) {
            rowIds[i] = ids.next();
        }
        store.replaceSnapshots(userId, rows, rowIds);
        return rows.size();
    }

    // --- 재계산 요청 ---

    /** 원장이나 계좌 상태가 바뀐 사용자. 변경과 같은 트랜잭션에서 요청을 저장한다. 공개를 켜지 않았으면 아무것도 안 한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requestRebuild(UUID userId) {
        if (!preference(userId).enabled()) {
            return;
        }
        enqueue(userId);
    }

    /** 시세·환율을 받은 종목·통화의 자산을 가진 사용자(공개를 켠 사람만). */
    @Transactional
    public int requestRebuildAfterPriceUpdate(Collection<UUID> instrumentIds, Collection<String> currencies) {
        Set<UUID> users = new TreeSet<>(store.enabledUsersHolding(instrumentIds, currencies));
        users.forEach(this::enqueue);
        return users.size();
    }

    private void enqueue(UUID userId) {
        String parameters = "{\"userId\":\"" + userId + "\"}";
        queue.enqueue(
                new NewRequest(
                        ids.next(), JobType.BADGE_REBUILD, TriggerSource.SYSTEM, ExecutionMode.LIGHTWEIGHT, null, userId,
                        JobQueue.PRIORITY_INTERACTIVE, parameters, null, false),
                List.of(new NewTask(ids.next(), "USER", userId.toString(), parameters)),
                clock.instant());
    }

    // --- 표시 ---

    /**
     * 지금 보여 줘도 되는 라벨만 돌려준다. 종목 게시판 글과 그 댓글의 (작성자, 그 종목)에만 쓴다.
     * 조건에 안 맞는 것은 이유를 알리지 않고 그냥 없다.
     */
    @Transactional(readOnly = true)
    public Map<Subject, List<BadgeView>> visibleBadges(Collection<Subject> subjects) {
        Map<Subject, List<BadgeView>> result = new HashMap<>();
        if (subjects.isEmpty()) {
            return result;
        }
        Set<UUID> users = new HashSet<>();
        Set<UUID> instruments = new HashSet<>();
        for (Subject subject : subjects) {
            users.add(subject.userId());
            instruments.add(subject.instrumentId());
        }
        Set<Subject> wanted = new HashSet<>(subjects);
        Map<UUID, Preference> preferences = store.preferences(users);
        Map<UUID, UserState> states = store.userStates(users);
        Instant now = clock.instant();
        for (SnapshotRow row : store.snapshots(users, instruments)) {
            Subject subject = new Subject(row.userId(), row.instrumentId());
            Preference preference = preferences.get(row.userId());
            UserState state = states.get(row.userId());
            if (!wanted.contains(subject) || preference == null || state == null) {
                continue;
            }
            if (!BadgeRules.visible(
                    state.accountActive(), preference.enabled(), preference.consentVersion(), row.consentVersion(),
                    preference.hiddenInstrumentIds().contains(row.instrumentId()), row.validUntil(),
                    state.ledgerGeneration(), row.ledgerGeneration(), now)) {
                continue;
            }
            boolean demo = BadgeRules.demo(row.code(), row.priceSource());
            result.computeIfAbsent(subject, key -> new ArrayList<>())
                    .add(new BadgeView(row.code(), row.code().text(), BadgeRules.TOOLTIP, row.calculatedAt(), demo));
        }
        return result;
    }

    public static UUID userIdOf(String fixedParametersJson) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                .matcher(fixedParametersJson);
        if (!matcher.find()) {
            throw new IllegalArgumentException("userId is missing");
        }
        return UUID.fromString(matcher.group());
    }

    private static DomainException invalid(String field, String message) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }
}
