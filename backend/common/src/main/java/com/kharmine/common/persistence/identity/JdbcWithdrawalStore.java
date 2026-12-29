package com.kharmine.common.persistence.identity;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.instant;
import static com.kharmine.common.persistence.Sql.utc;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.identity.WithdrawalService;
import com.kharmine.common.application.identity.WithdrawalService.Erased;
import com.kharmine.common.application.identity.WithdrawalService.RequestRow;
import com.kharmine.common.domain.identity.AccountStatus;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 탈퇴 요청과 삭제 범위 (DB 10장, ADR 0015). 새 테이블이 사용자 데이터를 담게 되면 여기에도 추가해야 한다
 * ({@code WithdrawalAcceptanceIT}가 사용자를 가리키는 컬럼이 모두 다뤄졌는지 검사한다).
 */
@Repository
class JdbcWithdrawalStore implements WithdrawalService.Store {

    private static final String BLANK = "(삭제됨)";

    private final JdbcClient jdbc;

    JdbcWithdrawalStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insertRequest(UUID id, UUID userId, String policyVersion, UUID jobRequestId, Instant now) {
        jdbc.sql("""
                        INSERT INTO account_deletion_request (id, user_id, status, policy_version, requested_at,
                            job_request_id)
                        VALUES (?, ?, 'REQUESTED', ?, ?, ?)
                        """)
                .params(bytes(id), bytes(userId), policyVersion, utc(now), bytes(jobRequestId))
                .update();
    }

    @Override
    public Optional<RequestRow> findRequest(UUID id) {
        return jdbc.sql("SELECT id, status, requested_at, job_request_id FROM account_deletion_request WHERE id = ?")
                .param(bytes(id))
                .query((rs, n) -> new RequestRow(
                        uuid(rs, "id"), rs.getString("status"), instant(rs, "requested_at"), uuid(rs, "job_request_id")))
                .optional();
    }

    @Override
    public Optional<AccountStatus> lockUser(UUID userId) {
        return jdbc.sql("SELECT account_status FROM app_user WHERE id = ? FOR UPDATE")
                .param(bytes(userId))
                .query(String.class)
                .optional()
                .map(AccountStatus::valueOf);
    }

    @Override
    public void markCompleted(UUID userId, Instant now) {
        jdbc.sql("""
                        UPDATE account_deletion_request SET status = 'COMPLETED', processed_at = ?, sanitized_error = NULL
                        WHERE user_id = ?
                        """)
                .params(utc(now), bytes(userId))
                .update();
    }

    @Override
    public void markFailed(UUID userId, String errorCode) {
        jdbc.sql("""
                        UPDATE account_deletion_request SET status = 'FAILED', sanitized_error = ?
                        WHERE user_id = ? AND status <> 'COMPLETED'
                        """)
                .params(errorCode, bytes(userId))
                .update();
    }

    @Override
    public Erased eraseUserData(UUID userId, Instant now) {
        byte[] user = bytes(userId);
        // 잠금 순서는 다른 경로와 같다: 사용자(호출자가 잠금) → 계좌 → 포트폴리오(ID 순서).
        jdbc.sql("SELECT id FROM asset_account WHERE owner_user_id = ? ORDER BY id FOR UPDATE")
                .param(user).query(byte[].class).list();
        jdbc.sql("SELECT id FROM portfolio WHERE owner_user_id = ? ORDER BY id FOR UPDATE")
                .param(user).query(byte[].class).list();

        // 평가 스냅샷: 행만 남긴다(INV-05의 예외). 항목과 입력 참조는 보유 종목을 드러내므로 지운다.
        run("""
                DELETE r FROM valuation_input_reference r
                JOIN portfolio_snapshot s ON s.id = r.snapshot_id JOIN portfolio p ON p.id = s.portfolio_id
                WHERE p.owner_user_id = ?
                """, user);
        run("""
                DELETE i FROM portfolio_snapshot_item i
                JOIN portfolio_snapshot s ON s.id = i.snapshot_id JOIN portfolio p ON p.id = s.portfolio_id
                WHERE p.owner_user_id = ?
                """, user);
        int snapshots = jdbc.sql("""
                        UPDATE portfolio_snapshot s JOIN portfolio p ON p.id = s.portfolio_id
                        SET s.total_value_krw = NULL, s.known_value_krw = NULL, s.unknown_asset_slot_ids = NULL,
                            s.excluded_asset_slot_ids = NULL,
                            s.redacted_at = COALESCE(s.redacted_at, ?),
                            s.redaction_reason = COALESCE(s.redaction_reason, 'USER_WITHDRAWN')
                        WHERE p.owner_user_id = ?
                        """)
                .params(utc(now), user)
                .update();

        // 추가 리포트와 태그. 본문 파일은 호출자가 삭제 예약한다.
        run("DELETE FROM portfolio_report_tag WHERE owner_user_id = ?", user);
        run("DELETE FROM report_tag WHERE owner_user_id = ?", user);
        for (String child : new String[] {
            "portfolio_report_instrument", "portfolio_report_draft", "portfolio_report_revision"}) {
            run("DELETE c FROM " + child
                    + " c JOIN portfolio_report r ON r.id = c.report_id WHERE r.owner_user_id = ?", user);
        }
        int reports = run("DELETE FROM portfolio_report WHERE owner_user_id = ?", user);

        // 점검 기록(정정 기록이 앞 기록을 가리키므로 연결을 먼저 끊는다)·초안·목표·배정.
        run("""
                UPDATE portfolio_review v JOIN portfolio p ON p.id = v.portfolio_id
                SET v.correction_of_review_id = NULL WHERE p.owner_user_id = ?
                """, user);
        run("DELETE v FROM portfolio_review v JOIN portfolio p ON p.id = v.portfolio_id WHERE p.owner_user_id = ?", user);
        run("DELETE d FROM portfolio_plan_draft d JOIN portfolio p ON p.id = d.portfolio_id WHERE p.owner_user_id = ?",
                user);
        run("""
                DELETE t FROM portfolio_target t
                JOIN portfolio_plan_version v ON v.id = t.plan_version_id JOIN portfolio p ON p.id = v.portfolio_id
                WHERE p.owner_user_id = ?
                """, user);
        run("DELETE FROM portfolio_allocation WHERE owner_user_id = ?", user);

        // 계획 버전·포트폴리오: 번호와 시각만 남긴다.
        jdbc.sql("""
                        UPDATE portfolio_plan_version v JOIN portfolio p ON p.id = v.portfolio_id
                        SET v.report_title = ?, v.report_summary = NULL, v.change_reason = ?, v.outline_json = JSON_ARRAY(),
                            v.body_sha256 = REPEAT('0', 64), v.body_chars = 0, v.reading_minutes = 0,
                            v.default_tolerance_pp = 0
                        WHERE p.owner_user_id = ?
                        """)
                .params(BLANK, BLANK, user)
                .update();
        int portfolios = jdbc.sql("""
                        UPDATE portfolio SET name = ?, description = NULL, status = 'ARCHIVED', version = version + 1,
                            state_generation = state_generation + 1, updated_at = ?
                        WHERE owner_user_id = ?
                        """)
                .params(BLANK, utc(now), user)
                .update();

        // 원장·보유·계좌. 거래와 리비전이 서로를 가리키므로 포인터를 먼저 끊는다.
        run("DELETE h FROM holding_current h JOIN asset_slot s ON s.id = h.asset_slot_id WHERE s.owner_user_id = ?", user);
        run("DELETE FROM asset_slot WHERE owner_user_id = ?", user);
        run("UPDATE ledger_entry SET current_revision_id = NULL WHERE owner_user_id = ?", user);
        run("DELETE r FROM ledger_entry_revision r JOIN ledger_entry e ON e.id = r.entry_id WHERE e.owner_user_id = ?",
                user);
        int transactions = run("DELETE FROM ledger_entry WHERE owner_user_id = ?", user);
        int accounts = run("DELETE FROM asset_account WHERE owner_user_id = ?", user);

        // 라벨·내가 건 차단·토큰. 남이 나를 차단한 기록은 그 사람의 설정이라 두고, 글·댓글은 닉네임과 함께 남긴다.
        run("DELETE FROM badge_snapshot WHERE user_id = ?", user);
        run("DELETE FROM badge_hidden_instrument WHERE user_id = ?", user);
        run("DELETE FROM badge_preference WHERE user_id = ?", user);
        run("DELETE FROM user_block WHERE blocker_user_id = ?", user);
        run("DELETE FROM verification_token WHERE user_id = ?", user);
        run("DELETE FROM user_mfa WHERE user_id = ?", user);
        run("DELETE FROM ai_access_key WHERE user_id = ?", user);
        return new Erased(accounts, transactions, reports, portfolios, snapshots);
    }

    private int run(String sql, byte[] user) {
        return jdbc.sql(sql).param(user).update();
    }
}
