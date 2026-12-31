package com.kharmine.common.domain.marketdata;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Currency;
import java.util.List;
import java.util.Set;

/**
 * 외부 시세·종목 마스터·환율을 받는 유일한 창구 (ARCH 11장, D-20).
 *
 * <p>요청에 사용자 ID·계좌·수량을 넣지 않는다 (INV-11). 구현은 {@code integrations} 패키지에만 두며,
 * 워커만 호출한다. GET API와 요청 스레드는 호출하지 않는다 (D-14).
 */
public interface MarketDataAdapter {

    MarketDataCapabilities capabilities();

    /** 일부 종목 실패는 예외가 아니라 {@link PriceResult#missing()}으로 돌려준다. */
    PriceResult getPrices(Set<InstrumentRef> instruments, Instant valuationAt, PricePolicy policy);

    /** {@code base}는 KRW. rate = quote 통화 1단위의 base 값. */
    FxResult getFxRates(Set<Currency> quoteCurrencies, Currency base, Instant valuationAt);

    InstrumentMasterPage listInstruments(String market, String pageCursor);

    /**
     * 한 종목의 일별 종가(양 끝 포함, 수정주가 아님). 지원하지 않는 시장이면 빈 목록.
     * 오늘 장중 값이 섞여 올 수 있으므로 저장하는 쪽이 마감이 지난 날짜만 남긴다(ADR 0041).
     */
    List<DailyClose> getDailyCloses(InstrumentRef instrument, LocalDate from, LocalDate to);
}
