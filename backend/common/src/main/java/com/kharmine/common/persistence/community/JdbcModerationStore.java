package com.kharmine.common.persistence.community;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.instant;
import static com.kharmine.common.persistence.Sql.utc;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.community.ModerationStore;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcModerationStore implements ModerationStore {

    private final JdbcClient jdbc;

    JdbcModerationStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Instant> communityRestrictedUntil(UUID userId) {
        // 제한이 없으면 빈 값. 사용자가 없는 경우는 호출자가 먼저 확인한다.
        return jdbc.sql("SELECT community_restricted_until FROM app_user WHERE id = ?")
                .param(bytes(userId))
                .query((rs, n) -> Optional.ofNullable(instant(rs, "community_restricted_until")))
                .optional()
                .orElseThrow(() -> new IllegalArgumentException("No such user"));
    }

    @Override
    public void setCommunityRestriction(UUID userId, Instant until, Instant now) {
        // 계정 상태와 별개인 값이라 낙관적 잠금 버전은 올리지 않는다(사용자 앱의 프로필 ETag가 바뀌지 않게).
        jdbc.sql("UPDATE app_user SET community_restricted_until = ?, updated_at = ? WHERE id = ?")
                .params(utc(until), utc(now), bytes(userId))
                .update();
    }

    @Override
    public Optional<ReportState> findReport(UUID reportId) {
        return jdbc.sql("SELECT id, status, target_type, target_id FROM community_report WHERE id = ? FOR UPDATE")
                .param(bytes(reportId))
                .query((rs, n) -> new ReportState(
                        uuid(rs, "id"), rs.getString("status"), rs.getString("target_type"), uuid(rs, "target_id")))
                .optional();
    }

    @Override
    public boolean closeReport(UUID reportId, String status, UUID resolverUserId, String reason) {
        return jdbc.sql("""
                        UPDATE community_report SET status = ?, resolved_by_operator_id = ?, resolution_reason = ?
                        WHERE id = ? AND status = 'OPEN'
                        """)
                .params(status, bytes(resolverUserId), reason, bytes(reportId))
                .update() == 1;
    }

    @Override
    public Optional<SharedReportState> lockSharedReport(UUID reportId) {
        return jdbc.sql("""
                        SELECT (visibility = 'PUBLIC' AND status = 'ACTIVE' AND latest_revision_no IS NOT NULL) AS shared,
                               hidden_by_operator
                        FROM portfolio_report WHERE id = ? AND status <> 'DELETED' FOR UPDATE
                        """)
                .param(bytes(reportId))
                .query((rs, n) -> new SharedReportState(rs.getBoolean("shared"), rs.getBoolean("hidden_by_operator")))
                .optional();
    }

    @Override
    public void setSharedReportHidden(UUID reportId, boolean hidden) {
        // 작성자의 편집 중인 버전(ETag)이 어긋나지 않게 낙관적 잠금 버전은 올리지 않는다.
        jdbc.sql("UPDATE portfolio_report SET hidden_by_operator = ? WHERE id = ?")
                .params(hidden, bytes(reportId))
                .update();
    }
}
