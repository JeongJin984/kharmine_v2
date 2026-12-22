package com.kharmine.common.application.ops;

import io.micrometer.core.instrument.Metrics;
import java.time.Duration;

/**
 * 관찰 지표의 이름과 기록 (ARCH 7장). 전역 레지스트리에 기록하므로 Prometheus 레지스트리가 없으면(테스트·migrate) 아무 일도 없다.
 * 라벨에는 유형·상태·종류 같은 고정된 값만 넣는다. 계좌·이메일·사용자 ID·taskId는 넣지 않는다.
 */
public final class Telemetry {

    private Telemetry() {
    }

    /** 끝난 작업 요청. Prometheus에서는 {@code job_request_total}. */
    public static void jobRequestFinished(String jobType, String status) {
        Metrics.counter("job.request", "jobType", jobType, "status", status).increment();
    }

    public static void jobTaskDuration(String jobType, String status, Duration duration) {
        Metrics.timer("job.task.duration", "jobType", jobType, "status", status).record(duration);
    }

    public static void providerError(String kind) {
        Metrics.counter("provider.error", "kind", kind).increment();
    }

    public static void leaseLost() {
        Metrics.counter("lease.lost").increment();
    }

    public static void ledgerCacheMismatch(int slots) {
        Metrics.counter("ledger.cache.mismatch").increment(slots);
    }

    public static void valuationFailed() {
        Metrics.counter("valuation.failed").increment();
    }

    public static void authenticationFailed() {
        Metrics.counter("authentication.failed").increment();
    }

    public static void authorizationDenied() {
        Metrics.counter("authorization.denied").increment();
    }

    /** @param operation put, get, delete */
    public static void reportStorageError(String operation) {
        Metrics.counter("report.storage.error", "operation", operation).increment();
    }
}
