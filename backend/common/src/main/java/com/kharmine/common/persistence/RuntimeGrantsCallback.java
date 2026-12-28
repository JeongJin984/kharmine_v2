package com.kharmine.common.persistence;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 마이그레이션이 끝날 때마다 런타임 DB 계정의 테이블 권한을 맞춘다.
 *
 * <p>런타임 계정은 DDL 권한이 없고(DB 1장), {@code audit_log}에는 SELECT·INSERT만 받는다. 그래서 감사 로그는
 * 애플리케이션 계정으로 고치거나 지울 수 없다(admin ARCH 1장). MySQL은 스키마 단위 권한에서 한 테이블만 뺄 수
 * 없으므로 테이블마다 권한을 준다. 새 테이블이 생겨도 다음 마이그레이션 때 자동으로 반영된다.
 *
 * <p>{@code DB_RUNTIME_USERNAME}이 비어 있으면 아무것도 하지 않는다(계정 하나로 도는 테스트 등).
 */
@Component
public class RuntimeGrantsCallback implements Callback {

    static final String APPEND_ONLY_TABLE = "audit_log";
    private static final String FLYWAY_HISTORY = "flyway_schema_history";
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_]{1,64}");

    private final String runtimeUsername;

    public RuntimeGrantsCallback(@Value("${DB_RUNTIME_USERNAME:}") String runtimeUsername) {
        this.runtimeUsername = runtimeUsername == null ? "" : runtimeUsername.strip();
        if (!this.runtimeUsername.isEmpty() && !IDENTIFIER.matcher(this.runtimeUsername).matches()) {
            throw new IllegalArgumentException("DB_RUNTIME_USERNAME must be alphanumeric or underscore.");
        }
    }

    @Override
    public boolean supports(Event event, Context context) {
        return event == Event.AFTER_MIGRATE && !runtimeUsername.isEmpty();
    }

    @Override
    public boolean canHandleInTransaction(Event event, Context context) {
        return false;
    }

    @Override
    public void handle(Event event, Context context) {
        try {
            apply(context.getConnection());
        } catch (SQLException e) {
            // 권한을 못 맞추면 migrate 작업을 실패시킨다. 앱이 잘못된 권한으로 뜨지 않게 한다.
            throw new IllegalStateException("Could not apply runtime table grants. sqlState=" + e.getSQLState(), e);
        }
    }

    @Override
    public String getCallbackName() {
        return "kharmineRuntimeGrants";
    }

    private void apply(Connection connection) throws SQLException {
        String schema = connection.getCatalog();
        if (schema == null || !IDENTIFIER.matcher(schema).matches()) {
            throw new SQLException("Unexpected schema name");
        }
        List<String> tables = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = ? AND table_type = 'BASE TABLE'")) {
            statement.setString(1, schema);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
        }
        try (Statement statement = connection.createStatement()) {
            for (String table : tables) {
                // 프레임워크·우리 마이그레이션이 만든 이름만 온다. 그래도 식별자 형식을 다시 확인한다.
                if (FLYWAY_HISTORY.equals(table) || !IDENTIFIER.matcher(table).matches()) {
                    continue;
                }
                String privileges =
                        APPEND_ONLY_TABLE.equalsIgnoreCase(table) ? "SELECT, INSERT" : "SELECT, INSERT, UPDATE, DELETE";
                statement.execute(
                        "GRANT " + privileges + " ON `" + schema + "`.`" + table + "` TO '" + runtimeUsername + "'@'%'");
            }
        }
    }
}
