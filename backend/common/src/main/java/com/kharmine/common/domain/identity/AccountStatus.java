package com.kharmine.common.domain.identity;

/** 계정 상태 (SPEC 5장): PENDING_VERIFICATION → ACTIVE ↔ SUSPENDED → WITHDRAWAL_PENDING → WITHDRAWN. */
public enum AccountStatus {
    PENDING_VERIFICATION,
    ACTIVE,
    SUSPENDED,
    WITHDRAWAL_PENDING,
    WITHDRAWN
}
