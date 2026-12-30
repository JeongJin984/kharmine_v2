package com.kharmine.common.domain.identity;

/**
 * 계정 상태 (SPEC 5장). {@code PENDING_VERIFICATION}은 이름만 남은 것이고, 뜻은 "운영자가 만들었고 아직 비밀번호를
 * 정하지 않음"이다(ADR 0036). 전이: PENDING_VERIFICATION → ACTIVE ↔ SUSPENDED → WITHDRAWAL_PENDING → WITHDRAWN.
 */
public enum AccountStatus {
    PENDING_VERIFICATION,
    ACTIVE,
    SUSPENDED,
    WITHDRAWAL_PENDING,
    WITHDRAWN
}
