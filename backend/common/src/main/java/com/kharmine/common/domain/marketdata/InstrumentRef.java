package com.kharmine.common.domain.marketdata;

import java.util.UUID;

/** 시세 요청 대상. 사용자·계좌·수량 정보는 담지 않는다 (INV-11). */
public record InstrumentRef(UUID instrumentId, String providerInstrumentId, String mic, String symbol) {
}
