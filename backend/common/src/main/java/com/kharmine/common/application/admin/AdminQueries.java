package com.kharmine.common.application.admin;

import com.kharmine.common.domain.identity.AccountStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 운영 화면용 읽기 (admin SPEC A3·A4·A5). 타인 금융정보(잔액·종목·수량·거래 내용)는 어떤 행에도 없다(INV-02).
 * 계좌 수와 마지막 거래 입력일만 보여 준다(A3 사용자 목록 항목).
 */
public interface AdminQueries {

    /** 서버 페이지네이션 한 쪽. 전체 건수는 세지 않고 다음 쪽이 있는지만 본다. */
    record Page<T>(List<T> items, int page, int size, boolean hasNext) {

        public boolean hasPrevious() {
            return page > 1;
        }
    }

    // --- 사용자 ---

    /**
     * {@code emailNormalized}가 있으면 그 이메일과 정확히 같은 사용자만, {@code nicknamePrefix}가 있으면 닉네임 앞부분이 같은
     * 사용자만 찾는다. 이메일은 부분 검색하지 않는다(이메일 목록을 훑어보는 용도로 쓰이지 않게).
     */
    record UserFilter(AccountStatus status, String groupCode, String emailNormalized, String nicknamePrefix) {
    }

    /** {@code maskedEmail}은 저장소에서 가린 값이다. 원래 이메일은 운영 화면으로 나가지 않는다. */
    record UserRow(
            UUID id,
            String maskedEmail,
            String nickname,
            Instant createdAt,
            AccountStatus status,
            List<String> groupCodes,
            List<String> roleCodes,
            Instant lastLoginAt,
            int accountCount,
            Instant lastLedgerEntryAt,
            Instant communityRestrictedUntil) {
    }

    record GroupMembership(UUID groupId, String code, String name, boolean builtIn) {
    }

    Page<UserRow> users(UserFilter filter, int page, int size);

    Optional<UserRow> user(UUID userId);

    List<GroupMembership> groupsOf(UUID userId);

    // --- 세션 ---

    record SessionRow(
            UUID managementId,
            UUID userId,
            String nickname,
            Instant authenticatedAt,
            Instant lastSeenAt,
            Instant absoluteExpiresAt,
            String maskedIp,
            String userAgentSummary) {
    }

    /** 실제 세션이 살아 있는 것만. {@code activeSince}가 있으면 그 뒤에 활동한 세션만(온라인). 사용자별로 모아 정렬한다. */
    Page<SessionRow> sessions(Instant now, Instant activeSince, int page, int size);

    int countOnlineUsers(Instant now, Instant activeSince);

    // --- 커뮤니티 신고 ---

    record ReportRow(
            UUID id,
            String targetType,
            UUID targetId,
            String reasonCode,
            String description,
            String status,
            Instant createdAt,
            String reporterNickname,
            String resolverNickname,
            String resolutionReason) {
    }

    /** 신고 대상의 공개 콘텐츠만. 작성자는 닉네임으로만 보여 준다. */
    record ReportedContent(
            String type,
            UUID id,
            UUID postId,
            String postTitle,
            String body,
            String status,
            String authorNickname,
            UUID authorUserId,
            Instant createdAt,
            Instant authorRestrictedUntil) {
    }

    Page<ReportRow> reports(String status, int page, int size);

    Optional<ReportRow> report(UUID reportId);

    Optional<ReportedContent> reportedContent(String targetType, UUID targetId);

    int countOpenReports();

    // --- 공개 리포트 ---

    /**
     * 작성자가 공개한 추가 리포트. 본문은 없다(admin은 저장소를 읽지 않는다). 포트폴리오 이름도 주지 않는다.
     *
     * @param shared 작성자가 지금도 공개해 두었는지. 아니면 제목·요약은 null이다(비공개 내용은 운영자도 못 본다)
     */
    record SharedReportRow(
            UUID id,
            String title,
            String summary,
            boolean shared,
            boolean hidden,
            Instant publishedAt,
            String authorNickname,
            UUID authorUserId,
            Instant authorRestrictedUntil) {
    }

    /**
     * @param hidden true면 숨긴 것, false면 지금 공개 중인 것
     * @param text 제목에 들어 있거나 작성자 닉네임과 같은 글자. null이면 거르지 않는다
     */
    Page<SharedReportRow> sharedReports(boolean hidden, String text, int page, int size);

    /** 공개 중이거나 숨긴 리포트만. 비공개 리포트는 있는지도 알려 주지 않는다. */
    Optional<SharedReportRow> sharedReport(UUID reportId);

    // --- 감사 로그 ---

    record AuditFilter(
            String action, UUID actorUserId, String targetType, String targetId, Instant from, Instant to) {
    }

    record AuditRow(
            UUID id,
            Instant occurredAt,
            String actorType,
            UUID actorUserId,
            String actorNickname,
            String action,
            String targetType,
            String targetId,
            String outcome,
            String reason,
            String requestId,
            String sanitizedBefore,
            String sanitizedAfter) {
    }

    record AuditCursor(Instant occurredAt, UUID id) {
    }

    /** 최신순 keyset. {@code after}가 있으면 그 행 다음부터. */
    List<AuditRow> auditLogs(AuditFilter filter, AuditCursor after, int limit);
}
