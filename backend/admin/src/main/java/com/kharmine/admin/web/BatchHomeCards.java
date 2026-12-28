package com.kharmine.admin.web;

import com.kharmine.admin.web.AdminHomeController.Card;
import com.kharmine.admin.web.AdminHomeController.HomeCards;
import com.kharmine.common.application.jobs.JobAdminService;
import com.kharmine.common.domain.iam.Permissions;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** 운영 현황의 배치 카드(batch:read). 건수만 보여 준다. */
@Component
@Order(1)
class BatchHomeCards implements HomeCards {

    private final JobAdminService jobs;
    private final Clock clock;

    BatchHomeCards(JobAdminService jobs, Clock clock) {
        this.jobs = jobs;
        this.clock = clock;
    }

    @Override
    public List<Card> cards(Set<String> permissions) {
        if (!permissions.contains(Permissions.BATCH_READ)) {
            return List.of();
        }
        int problems = jobs.problemRequestsSince(clock.instant().minus(Duration.ofHours(24)));
        return List.of(
                new Card("실패·부분 실패 작업", problems + "건", "최근 24시간(화면 갱신 제외)", "/admin/jobs?status=FAILED"),
                new Card("진행 중 작업", jobs.activeRequests() + "건", "대기·실행·중지 요청", "/admin/jobs"));
    }
}
