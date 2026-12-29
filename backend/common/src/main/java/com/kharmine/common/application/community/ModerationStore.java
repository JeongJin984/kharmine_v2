package com.kharmine.common.application.community;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** 운영자의 커뮤니티 변경 (admin SPEC A3 커뮤니티 제한, A5). 구현은 persistence 패키지. */
public interface ModerationStore {

    record ReportState(UUID id, String status, String targetType, UUID targetId) {
    }

    /** @param shared 작성자가 공개해 둔 활성 리포트인지 */
    record SharedReportState(boolean shared, boolean hidden) {
    }

    Optional<Instant> communityRestrictedUntil(UUID userId);

    void setCommunityRestriction(UUID userId, Instant until, Instant now);

    Optional<ReportState> findReport(UUID reportId);

    /** OPEN인 신고만 바꾼다. 이미 처리된 신고면 false. */
    boolean closeReport(UUID reportId, String status, UUID resolverUserId, String reason);

    /** 추가 리포트의 공개 상태를 잠그고 읽는다. 삭제한 리포트는 없다. */
    Optional<SharedReportState> lockSharedReport(UUID reportId);

    void setSharedReportHidden(UUID reportId, boolean hidden);
}
