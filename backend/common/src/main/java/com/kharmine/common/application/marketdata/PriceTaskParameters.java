package com.kharmine.common.application.marketdata;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 시세 작업의 고정 파라미터(JSON). 대상은 요청을 만들 때 고정한다(ARCH 12.1).
 * 종목 ID와 통화 코드뿐이고, 사용자·계좌·수량은 없다.
 */
public record PriceTaskParameters(String scopeKey, Set<UUID> instrumentIds, Set<String> currencies) {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public static String toJson(String scopeKey, Collection<UUID> instrumentIds, Collection<String> currencies) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("scopeKey", scopeKey);
        value.put("instrumentIds", instrumentIds.stream().map(UUID::toString).toList());
        value.put("currencies", currencies);
        return JSON.writeValueAsString(value);
    }

    public static PriceTaskParameters fromJson(String json) {
        JsonNode node = JSON.readTree(json);
        Set<UUID> instruments = new LinkedHashSet<>();
        node.path("instrumentIds").forEach(id -> instruments.add(UUID.fromString(id.asString())));
        Set<String> currencies = new LinkedHashSet<>();
        node.path("currencies").forEach(code -> currencies.add(code.asString()));
        return new PriceTaskParameters(node.path("scopeKey").asString(""), instruments, currencies);
    }
}
