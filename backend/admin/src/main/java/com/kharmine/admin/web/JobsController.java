package com.kharmine.admin.web;

import com.kharmine.admin.web.support.AdminFormat;
import com.kharmine.admin.web.support.AdminForms;
import com.kharmine.admin.web.support.AdminForms.Submission;
import com.kharmine.admin.web.support.AdminIds;
import com.kharmine.admin.web.support.BatchExecutions;
import com.kharmine.common.application.jobs.JobAdminService;
import com.kharmine.common.application.jobs.JobAdminService.ManualRun;
import com.kharmine.common.application.jobs.JobAdminService.RecalculationBasis;
import com.kharmine.common.application.jobs.JobAdminStore.AttemptRow;
import com.kharmine.common.application.jobs.JobAdminStore.RequestDetail;
import com.kharmine.common.application.jobs.JobAdminStore.RequestFilter;
import com.kharmine.common.application.jobs.JobQueue.JobStatus;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.security.AuthenticatedOperator;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * 배치 작업 목록·상세·수동 실행·재시작·중지·취소 (admin WEB 2.6, SPEC A6). 상세는 요청 → 대상(task) → 시도 →
 * Spring JobExecution을 이어서 보여 준다. 실행 ID와 task ID를 섞지 않는다. 사용자 금액·보유·시세 키는 어디에도 없다.
 */
@Controller
class JobsController {

    private final JobAdminService jobs;
    private final BatchExecutions executions;
    private final AdminForms forms;

    JobsController(JobAdminService jobs, BatchExecutions executions, AdminForms forms) {
        this.jobs = jobs;
        this.executions = executions;
        this.forms = forms;
    }

    @GetMapping("/admin/jobs")
    String list(
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String trigger,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String page,
            Model model) {
        RequestFilter filter = new RequestFilter(
                parse(JobType.class, type), parse(JobStatus.class, status), parse(TriggerSource.class, trigger),
                AdminFormat.parseDate(from, false), AdminFormat.parseDate(to, true), false);
        model.addAttribute("requests", jobs.requests(filter, AdminIds.page(page)));
        model.addAttribute("filter", Map.of(
                "type", blank(type), "status", blank(status), "trigger", blank(trigger), "from", blank(from),
                "to", blank(to)));
        model.addAttribute("types", JobType.values());
        model.addAttribute("statuses", JobStatus.values());
        model.addAttribute("triggers", TriggerSource.values());
        boolean running = jobs.activeRequests() > 0;
        model.addAttribute("autoRefresh", running);
        return "admin/jobs";
    }

    @GetMapping("/admin/jobs/new")
    String newJob(Model model) {
        model.addAttribute("preview", jobs.preview());
        model.addAttribute("maxTargets", JobAdminService.MAX_TARGETS);
        return "admin/job-new";
    }

    @PostMapping("/admin/jobs")
    String create(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) String targets,
            @RequestParam(required = false) String basis,
            @RequestParam(required = false) String at,
            @RequestParam(required = false) String dryRun,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        boolean dry = "true".equals(dryRun);
        return forms.submit(user, request, token, Submission.reauthenticated("/admin/jobs/new",
                dry ? "검증 전용 실행을 접수했습니다. 가격·평가·라벨은 바뀌지 않습니다." : "작업을 접수했습니다. worker가 처리합니다."),
                flash, () -> {
                    JobType jobType = parse(JobType.class, type);
                    if (jobType == null) {
                        throw new DomainException(ErrorCode.INVALID_REQUEST, "작업 유형을 고르세요.", Map.of("field", "type"));
                    }
                    ManualRun run = new ManualRun(
                            jobType,
                            !"LISTED".equals(scope),
                            ids(targets),
                            "AT".equals(basis) ? RecalculationBasis.AT : RecalculationBasis.CURRENT,
                            AdminFormat.parseDateTime(at, "at"),
                            dry);
                    // 시세 갱신의 "종목 지정"이 아니면 대상 칸은 쓰지 않는다(재계산·라벨은 항상 지정).
                    if (jobType == JobType.PRICE_SYNC && run.allInstruments()) {
                        run = new ManualRun(jobType, true, List.of(), run.basis(), run.at(), dry);
                    }
                    return "/admin/jobs/" + jobs.requestManual(user.operatorId(), run, reason, AdminForms.requestId(request));
                });
    }

    @GetMapping("/admin/jobs/{jobRequestId}")
    String detail(@PathVariable String jobRequestId, Model model) {
        RequestDetail detail = jobs.request(AdminIds.parse(jobRequestId)).orElseThrow(AdminIds::notFound);
        // 시도마다 Spring Batch 실행 정보를 붙인다(SPRING_BATCH 작업만 실행 ID가 있다).
        Map<Long, BatchExecutions.ExecutionView> batch = new LinkedHashMap<>();
        detail.tasks().forEach(task -> task.attempts().stream()
                .map(AttemptRow::batchJobExecutionId)
                .filter(java.util.Objects::nonNull)
                .forEach(id -> executions.execution(id).ifPresent(view -> batch.put(id, view))));
        model.addAttribute("detail", detail);
        model.addAttribute("executions", batch);
        JobStatus status = detail.request().status();
        model.addAttribute("canRestart", List.of(JobStatus.FAILED, JobStatus.PARTIAL_FAILED, JobStatus.STOPPED,
                JobStatus.RECOVERY_REQUIRED).contains(status));
        model.addAttribute("canStop", status == JobStatus.RUNNING || status == JobStatus.QUEUED);
        model.addAttribute("canCancel", status == JobStatus.QUEUED);
        model.addAttribute("autoRefresh", List.of(JobStatus.QUEUED, JobStatus.RUNNING, JobStatus.STOP_REQUESTED)
                .contains(status));
        return "admin/job";
    }

    @PostMapping("/admin/jobs/{jobRequestId}/{operation:restart|stop|cancel}")
    String operate(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String jobRequestId,
            @PathVariable String operation,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(jobRequestId);
        String page = "/admin/jobs/" + id;
        String message = switch (operation) {
            case "restart" -> "실패·중단된 대상을 다시 대기열에 넣었습니다.";
            case "stop" -> "중지를 요청했습니다. 실행 중인 단계는 다음 확인 지점에서 멈춥니다.";
            default -> "작업을 취소했습니다.";
        };
        return forms.submit(user, request, token, Submission.of(page, message), flash, () -> {
            String requestId = AdminForms.requestId(request);
            switch (operation) {
                case "restart" -> jobs.restart(user.operatorId(), id, reason, requestId);
                case "stop" -> jobs.stop(user.operatorId(), id, reason, requestId);
                default -> jobs.cancel(user.operatorId(), id, reason, requestId);
            }
            return page;
        });
    }

    /** 대상 ID 입력: 쉼표·공백·줄바꿈으로 나눈다. 형식이 틀리면 입력 오류. */
    private static List<UUID> ids(String text) {
        List<UUID> result = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return result;
        }
        for (String part : text.split("[\\s,]+")) {
            if (part.isBlank()) {
                continue;
            }
            try {
                result.add(UUID.fromString(part.strip()));
            } catch (IllegalArgumentException e) {
                throw new DomainException(ErrorCode.INVALID_REQUEST, "대상 ID 형식이 올바르지 않습니다.", Map.of("field", "targets"));
            }
            if (result.size() > JobAdminService.MAX_TARGETS) {
                throw new DomainException(ErrorCode.INVALID_REQUEST,
                        "대상은 " + JobAdminService.MAX_TARGETS + "개까지 지정할 수 있습니다.", Map.of("field", "targets"));
            }
        }
        return result;
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String blank(String value) {
        return value == null ? "" : value;
    }
}
