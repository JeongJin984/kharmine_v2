package com.kharmine.common.domain.ledger;

/** 계좌 구분 (SPEC 6장, ADR 0027). 한 포트폴리오에 섞지 않는다(INV-22). */
public enum AssetAccountKind {
    /** 증권사에서 불러온 계좌. */
    REAL,
    /** 사용자가 직접 만든 가상 계좌. */
    VIRTUAL
}
