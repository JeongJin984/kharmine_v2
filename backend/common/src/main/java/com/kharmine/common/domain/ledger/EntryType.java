package com.kharmine.common.domain.ledger;

/** 거래 유형 (SPEC 6장). */
public enum EntryType {
    OPENING_POSITION(true, false),
    BUY(true, false),
    SELL(true, false),
    CASH_IN(false, true),
    CASH_OUT(false, true),
    DIVIDEND(true, true),
    FEE(false, true),
    TAX(false, true),
    /** 종목 또는 현금 중 하나를 "지금 값"으로 맞춘다. 차이만큼 원장에 기록한다. */
    ADJUSTMENT(false, false);

    private final boolean instrumentRequired;
    private final boolean cashAmountRequired;

    EntryType(boolean instrumentRequired, boolean cashAmountRequired) {
        this.instrumentRequired = instrumentRequired;
        this.cashAmountRequired = cashAmountRequired;
    }

    public boolean instrumentRequired() {
        return instrumentRequired;
    }

    public boolean cashAmountRequired() {
        return cashAmountRequired;
    }

    /** 종목 수량을 양수로 입력받는 유형. */
    public boolean quantityRequired() {
        return this == OPENING_POSITION || this == BUY || this == SELL;
    }
}
