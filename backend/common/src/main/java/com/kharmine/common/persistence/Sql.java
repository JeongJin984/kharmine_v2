package com.kharmine.common.persistence;

import com.kharmine.common.domain.id.UuidV7;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** 명시적 SQL 저장소가 함께 쓰는 변환. ID는 BINARY(16), 시각은 UTC DATETIME(6)이다(DB 1장). */
public final class Sql {

    private Sql() {
    }

    public static byte[] bytes(UUID id) {
        return id == null ? null : UuidV7.toBytes(id);
    }

    public static List<byte[]> bytes(Collection<UUID> ids) {
        return ids.stream().map(Sql::bytes).toList();
    }

    public static UUID uuid(ResultSet rs, String column) throws SQLException {
        byte[] value = rs.getBytes(column);
        return value == null ? null : UuidV7.fromBytes(value);
    }

    /** DATETIME(6)은 마이크로초까지다. 반올림돼 미래 시각이 되지 않도록 잘라서 넣는다. */
    public static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    public static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
