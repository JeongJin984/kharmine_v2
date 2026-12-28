package com.kharmine.common.domain.marketdata;

/**
 * 제공자 호출 전체가 실패한 경우. 일부 종목만 못 받은 것은 예외가 아니라 {@link PriceResult#missing()}이다.
 * 메시지에 키·토큰·응답 원문을 넣지 않는다.
 */
public class MarketDataException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public enum Kind {
        /** 응답 없음. 제한된 횟수만큼 다시 시도한다. */
        TIMEOUT,
        /** 5xx 등 일시 장애. 다시 시도한다. */
        SERVER_ERROR,
        /** 호출 한도 초과. {@code retryAfterSeconds}만큼 기다린 뒤 다시 시도한다. */
        RATE_LIMITED,
        /** 운영자 키 인증 실패. 다시 시도하지 않는다. */
        AUTH_FAILED
    }

    private final Kind kind;
    private final long retryAfterSeconds;

    public MarketDataException(Kind kind, long retryAfterSeconds) {
        super("Market data provider call failed: " + kind);
        this.kind = kind;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public Kind kind() {
        return kind;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
