package com.kharmine.common.application.report;

import com.kharmine.common.domain.report.ReportRules.OutlineEntry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 발행 때 계산한 목차를 {@code outline_json} 컬럼에 넣고 꺼낸다: {@code [{level, text, anchor}]}. */
public final class OutlineJson {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private OutlineJson() {
    }

    public static String write(List<OutlineEntry> outline) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (OutlineEntry entry : outline) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("level", entry.level());
            row.put("text", entry.text());
            row.put("anchor", entry.anchor());
            rows.add(row);
        }
        return JSON.writeValueAsString(rows);
    }

    public static List<OutlineEntry> read(String json) {
        List<OutlineEntry> outline = new ArrayList<>();
        for (JsonNode node : JSON.readTree(json)) {
            outline.add(new OutlineEntry(
                    node.path("level").asInt(), node.path("text").asString(), node.path("anchor").asString()));
        }
        return outline;
    }
}
