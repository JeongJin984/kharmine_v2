package com.kharmine.worker;

import com.kharmine.common.application.jobs.LightweightTaskRunner;
import com.kharmine.common.application.jobs.SchedulePlanner;
import com.kharmine.worker.batch.BatchTaskLauncher;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * worker의 백그라운드 루프. 큐를 주기적으로 들여다보고 일을 가져온다.
 *
 * <ul>
 *   <li>화면 시세 갱신(LIGHTWEIGHT): 스레드 둘. 큐가 비면 잠깐 쉰다.</li>
 *   <li>배치 작업(SPRING_BATCH): 스레드 하나. 운영자 중지 요청은 2초마다 확인한다.</li>
 *   <li>스케줄 등록: 30초마다(끄려면 {@code BATCH_SCHEDULER_ENABLED=false}).</li>
 * </ul>
 * 테스트에서는 {@code kharmine.worker.loops-enabled=false}로 끄고 각 부품을 직접 부른다.
 */
@Component
class WorkerLoops implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(WorkerLoops.class);
    private static final Duration IDLE = Duration.ofMillis(500);
    private static final Duration PLAN_INTERVAL = Duration.ofSeconds(30);
    private static final Duration STOP_CHECK_INTERVAL = Duration.ofSeconds(2);

    private final LightweightTaskRunner lightweight;
    private final BatchTaskLauncher batch;
    private final SchedulePlanner planner;
    private final boolean enabled;
    private final boolean schedulerEnabled;
    private final List<Thread> threads = new ArrayList<>();
    private volatile boolean running;

    WorkerLoops(
            LightweightTaskRunner lightweight,
            BatchTaskLauncher batch,
            SchedulePlanner planner,
            @Value("${kharmine.worker.loops-enabled:true}") boolean enabled,
            @Value("${BATCH_SCHEDULER_ENABLED:true}") boolean schedulerEnabled) {
        this.lightweight = lightweight;
        this.batch = batch;
        this.planner = planner;
        this.enabled = enabled;
        this.schedulerEnabled = schedulerEnabled;
    }

    @Override
    public void start() {
        running = true;
        if (!enabled) {
            return;
        }
        spawn("price-refresh-1", lightweight::runNext, IDLE);
        spawn("price-refresh-2", lightweight::runNext, IDLE);
        spawn("batch", batch::runNext, IDLE);
        spawn("stop-watcher", () -> {
            batch.applyStopRequests();
            return false;
        }, STOP_CHECK_INTERVAL);
        if (schedulerEnabled) {
            spawn("schedule-planner", () -> {
                planner.planDue();
                return false;
            }, PLAN_INTERVAL);
        }
        log.info("Worker loops started. schedulerEnabled={}", schedulerEnabled);
    }

    /** {@code work}가 true를 돌려주면 바로 다음 일을 보고, false면 {@code idle}만큼 쉰다. */
    private void spawn(String name, BooleanSupplier work, Duration idle) {
        Thread thread = new Thread(() -> {
            while (running) {
                boolean didWork = false;
                try {
                    didWork = work.getAsBoolean();
                } catch (RuntimeException e) {
                    // 루프가 죽지 않게 하고, 예외 종류만 남긴다.
                    log.error("Worker loop error. loop={} type={}", name, e.getClass().getName());
                }
                if (!didWork) {
                    try {
                        Thread.sleep(idle.toMillis());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }, "kharmine-" + name);
        thread.setDaemon(true);
        threads.add(thread);
        thread.start();
    }

    @Override
    public void stop() {
        running = false;
        threads.forEach(Thread::interrupt);
        for (Thread thread : threads) {
            try {
                thread.join(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        threads.clear();
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
