package com.kharmine.worker.batch;

import com.kharmine.common.application.jobs.JobQueue.ClaimedTask;
import com.kharmine.common.application.marketdata.PriceFetcher.Outcome;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * 지금 이 프로세스에서 실행 중인 배치 대상. 실행기가 큐에서 가져온 대상을 넣어 두면 단계가 taskId로 찾아 쓰고,
 * 끝나면 업무 결과(건수)를 남긴다. Batch 파라미터에는 taskId만 넣기 때문에 나머지는 여기서 전달한다.
 */
@Component
public class RunningTasks {

    private final Map<UUID, ClaimedTask> tasks = new ConcurrentHashMap<>();
    private final Map<UUID, Outcome> outcomes = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> stopRequested = ConcurrentHashMap.newKeySet();

    void start(ClaimedTask task) {
        tasks.put(task.taskId(), task);
        outcomes.remove(task.taskId());
        stopRequested.remove(task.taskId());
    }

    /** 운영자가 중지를 요청했다(admin SPEC A6). 단계는 다음 확인 지점에서 멈춘다. */
    void requestStop(UUID taskId) {
        if (tasks.containsKey(taskId)) {
            stopRequested.add(taskId);
        }
    }

    boolean stopRequested(UUID taskId) {
        return stopRequested.contains(taskId);
    }

    boolean isRunning(UUID taskId) {
        return tasks.containsKey(taskId);
    }

    ClaimedTask task(UUID taskId) {
        ClaimedTask task = tasks.get(taskId);
        if (task == null) {
            throw new IllegalStateException("No running task for this execution.");
        }
        return task;
    }

    void finish(UUID taskId, Outcome outcome) {
        outcomes.put(taskId, outcome);
    }

    /** 단계가 남긴 결과. 단계가 끝까지 가지 못했으면 null. */
    Outcome outcome(UUID taskId) {
        return outcomes.get(taskId);
    }

    void clear(UUID taskId) {
        tasks.remove(taskId);
        outcomes.remove(taskId);
        stopRequested.remove(taskId);
    }
}
