package com.kharmine.common.application.jobs;

import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.application.ops.Telemetry;
import com.kharmine.common.application.support.Idempotency;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 야간 정리 (ARCH 12장 DAILY_HOUSEKEEPING). 단계마다 짧은 트랜잭션으로 나눠 처리하고, 중간에 멈춰도 다시 돌리면 이어진다.
 * {@code keepGoing}은 묶음마다 부른다. 임대를 잃었거나 운영자가 중지했으면 false이고, 그 자리에서 멈춘다.
 */
@Service
public class HousekeepingService {

    private static final Logger log = LoggerFactory.getLogger(HousekeepingService.class);

    /** 끝난 작업의 보관 기간 (DB 9.1). */
    public static final Duration KEEP_LIGHTWEIGHT = Duration.ofDays(7);
    public static final Duration KEEP_BATCH = Duration.ofDays(180);
    /** 로그인 직후에는 세션 행이 아직 저장되지 않았을 수 있다. 이만큼 지난 활동만 끊긴 것으로 본다. */
    public static final Duration SESSION_GRACE = Duration.ofHours(1);

    private static final int PAGE = 500;

    public record AccountRef(UUID accountId, UUID ownerUserId) {
    }

    public interface Store {

        /** {@code after}보다 큰 계좌를 ID 순서로. 처음이면 null. */
        List<AccountRef> accountsAfter(UUID after, int limit);

        /**
         * 지워도 되는 끝난 요청. RECOVERY_REQUIRED와 미완료 요청, 아직 끝나지 않은 탈퇴의 작업은 넣지 않는다.
         */
        List<UUID> purgeableRequests(JobQueue.ExecutionMode mode, Instant finishedBefore, int limit);

        List<Long> batchExecutionIds(Collection<UUID> requestIds);

        void deleteRequests(Collection<UUID> requestIds);

        int deleteExpiredTokens(Instant now);

        int deleteStaleSessionActivities(Instant now, Instant authenticatedBefore);
    }

    /** Spring Batch 메타데이터 삭제. worker가 {@code JobRepository}로 구현한다(직접 DELETE 금지, DB 9.1). */
    @FunctionalInterface
    public interface BatchMetadata {

        void deleteInstancesOf(Collection<Long> jobExecutionIds);
    }

    private final Store store;
    private final LedgerService ledger;
    private final Idempotency.Store idempotency;
    private final TransactionTemplate tx;
    private final Clock clock;

    public HousekeepingService(
            Store store, LedgerService ledger, Idempotency.Store idempotency, TransactionTemplate tx, Clock clock) {
        this.store = store;
        this.ledger = ledger;
        this.idempotency = idempotency;
        this.tx = tx;
        this.clock = clock;
    }

    /** 멈추라는 신호를 받았다. */
    public static final class Interrupted extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Interrupted() {
            super(null, null, false, false);
        }
    }

    /**
     * 모든 계좌의 보유 캐시를 원장과 비교하고 다르면 원장으로 다시 만든다(INV-09).
     *
     * @return 고친 슬롯 수
     */
    public int verifyHoldings(BooleanSupplier keepGoing) {
        int repaired = 0;
        UUID after = null;
        while (true) {
            List<AccountRef> accounts = store.accountsAfter(after, PAGE);
            for (AccountRef account : accounts) {
                check(keepGoing);
                try {
                    repaired += ledger.verifyAndRebuildHoldings(account.ownerUserId(), account.accountId());
                } catch (DomainException e) {
                    if (e.code() != ErrorCode.RESOURCE_NOT_FOUND) {
                        throw e;
                    }
                    // 목록을 읽은 뒤 지워진 계좌다.
                }
                after = account.accountId();
            }
            if (accounts.size() < PAGE) {
                break;
            }
        }
        if (repaired > 0) {
            Telemetry.ledgerCacheMismatch(repaired);
            log.warn("Holding cache differed from the ledger and was rebuilt. slots={}", repaired);
        }
        return repaired;
    }

    /** 보관 기간이 지난 끝난 작업을 지운다. 업무 행과 메타데이터를 같은 트랜잭션에서 지워 한쪽만 남지 않게 한다. */
    public int purgeFinishedJobs(BatchMetadata metadata, BooleanSupplier keepGoing) {
        Instant now = clock.instant();
        return purge(JobQueue.ExecutionMode.LIGHTWEIGHT, now.minus(KEEP_LIGHTWEIGHT), metadata, keepGoing)
                + purge(JobQueue.ExecutionMode.SPRING_BATCH, now.minus(KEEP_BATCH), metadata, keepGoing);
    }

    private int purge(
            JobQueue.ExecutionMode mode, Instant before, BatchMetadata metadata, BooleanSupplier keepGoing) {
        int purged = 0;
        while (true) {
            check(keepGoing);
            Integer count = tx.execute(status -> {
                List<UUID> requests = store.purgeableRequests(mode, before, PAGE);
                if (requests.isEmpty()) {
                    return 0;
                }
                List<Long> executions = store.batchExecutionIds(requests);
                store.deleteRequests(requests);
                if (!executions.isEmpty()) {
                    metadata.deleteInstancesOf(executions);
                }
                return requests.size();
            });
            if (count == null || count == 0) {
                return purged;
            }
            purged += count;
        }
    }

    /** 만료된 멱등키 기록과 일회용 토큰. */
    public int deleteExpiredRecords() {
        Instant now = clock.instant();
        return idempotency.deleteExpired(now) + store.deleteExpiredTokens(now);
    }

    /** 실제 세션이 없어졌거나 절대 만료가 지난 세션 관리 정보. */
    public int deleteStaleSessionActivities() {
        Instant now = clock.instant();
        return store.deleteStaleSessionActivities(now, now.minus(SESSION_GRACE));
    }

    private static void check(BooleanSupplier keepGoing) {
        if (!keepGoing.getAsBoolean()) {
            throw new Interrupted();
        }
    }
}
