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
                        UPDATE community_report SET status = ?, resolved_by = ?, resolution_reason = ?
                        WHERE id = ? AND status = 'OPEN'
                        """)
                .params(status, bytes(resolverUserId), reason, bytes(reportId))
                .update() == 1;
    }
}
