package com.kharmine.common.application.accountimport;

import java.math.BigDecimal;
import java.util.List;

/**
 * 사용자가 넣은 증권사 키로 그 계좌의 보유를 한 번 읽는다 (SPEC 6.1, ADR 0020). 구현은 integrations 패키지.
 *
 * <p>구현은 키·토큰을 필드·캐시·DB·로그·예외 메시지에 남기지 않는다. 조회 TR만 부르고 주문 TR은 부르지 않는다.
 */
public interface BrokerAccountReader {

    enum Broker {
        LS_SEC("LS증권");

        private final String displayName;

        Broker(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    /** 요청 하나 동안만 메모리에 있다. {@code toString}은 값을 내지 않는다. */
    record Credentials(String appKey, String appSecret) {
        @Override
        public String toString() {
            return "Credentials[redacted]";
        }
    }

    /** 가져올 수 없는 이유. 가져올 수 있으면 null. */
    enum Unsupported {
        /** 신용·대출 잔고 (SPEC 2장 제외 범위). */
        CREDIT,
        /** 채권·CMA 등 현물 주식·ETF가 아닌 것. */
        NOT_A_STOCK,
        /** 서비스의 종목 목록에 없는 종목. */
        UNKNOWN_INSTRUMENT,
        /** 소수 수량을 기록할 수 없는 종목의 소수 수량. */
        FRACTIONAL_QUANTITY
    }

    /** @param market 우리 시장 코드(MIC). {@code averageCost}는 모르면 null */
    record Holding(
            String market, String symbol, String name, String currency, BigDecimal quantity, BigDecimal averageCost,
            Unsupported unsupported) {
    }

    /** 마이너스 예수금도 그대로 돌려준다. 저장할 수 있는 것은 양수뿐이다. */
    record Cash(String currency, BigDecimal amount) {
    }

    /** @param overseasRead 해외 잔고까지 읽었으면 true. false면 해외 보유가 있는지 알 수 없다 */
    record Balance(List<Holding> holdings, List<Cash> cash, boolean overseasRead) {
    }

    /** 실패하면 {@code MarketDataException}과 같은 분류의 예외를 던진다. */
    Balance read(Credentials credentials);
}
