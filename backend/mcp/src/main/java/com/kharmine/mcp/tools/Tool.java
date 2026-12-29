package com.kharmine.mcp.tools;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.node.ObjectNode;

/**
 * 도구 하나.
 *
 * @param permissions 사용자가 이 권한을 모두 가져야 쓸 수 있다. REST API의 같은 기능과 맞춘다
 * @param schema 인자의 JSON Schema
 */
record Tool(
        String name, String title, Effect effect, Set<String> permissions, String description, String schema,
        Handler handler) {

    enum Effect {
        READ,
        /** 새로 만들거나 더하기만 한다. */
        ADD,
        /** 이미 있는 것을 덮어쓰거나 지운다. AI 앱이 먼저 사용자에게 물을 수 있게 표시한다. */
        CHANGE
    }

    interface Handler {

        ObjectNode run(UUID userId, tools.jackson.databind.JsonNode arguments);
    }

    interface Group {

        List<Tool> tools();
    }
}
