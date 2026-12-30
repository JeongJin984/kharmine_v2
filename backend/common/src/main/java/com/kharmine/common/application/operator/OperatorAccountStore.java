package com.kharmine.common.application.operator;

import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.domain.identity.EmailAddress;
import com.kharmine.common.domain.identity.OperatorAccount;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 운영자 계정과 비밀번호 설정 토큰 저장소 (ADR 0039). 구현은 persistence 패키지. */
public interface OperatorAccountStore {

    /** 운영자 목록 화면의 한 줄. 이메일은 마스킹하지 않는다(운영자끼리 보는 업무 계정이다). */
    record OperatorRow(
            UUID id, String name, String email, AccountStatus status, List<String> groupCodes, boolean mfaEnrolled,
            Instant lastLoginAt, Instant createdAt) {
    }

    record TokenRow(UUID id, UUID operatorId, Instant expiresAt, Instant consumedAt) {
    }

    Optional<OperatorAccount> findById(UUID id);

    Optional<OperatorAccount> findByEmailNormalized(String emailNormalized);

    List<OperatorRow> list();

    Optional<OperatorRow> row(UUID id);

    /** {@code passwordHash}가 null이면 비밀번호를 정하기 전이다. */
    OperatorAccount insert(
            UUID id, EmailAddress email, String passwordHash, String name, AccountStatus status, Instant now);

    void changeStatus(UUID id, AccountStatus status, Instant now);

    void changePasswordHash(UUID id, String passwordHash, Instant now);

    void recordLogin(UUID id, Instant at);

    void insertToken(UUID id, UUID operatorId, String tokenHash, Instant expiresAt, Instant createdAt);

    /** 행을 잠그고 읽는다. 같은 토큰을 동시에 두 번 쓰지 못하게 한다. */
    Optional<TokenRow> findTokenByHashForUpdate(String tokenHash);

    void markTokenConsumed(UUID id, Instant at);

    /** 아직 안 쓴 토큰을 모두 못 쓰게 만든다(새 토큰 발급·비밀번호 설정 완료 시). */
    void consumeAllUnusedTokens(UUID operatorId, Instant at);
}
