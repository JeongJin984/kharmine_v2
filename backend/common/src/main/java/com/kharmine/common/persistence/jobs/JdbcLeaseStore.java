package com.kharmine.common.persistence.jobs;

import com.kharmine.common.application.jobs.LeaseStore;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.OptionalLong;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** resource_lease의 전역(GLOBAL) 행을 쓴다. 행은 마이그레이션이 만들어 둔다. */
@Repository
class JdbcLeaseStore implements LeaseStore {

    private static final String GLOBAL = "UUID_TO_BIN('00000000-0000-0000-0000-000000000000')";

    private final JdbcClient jdbc;

    JdbcLeaseStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public OptionalLong acquire(String resourceType, String ownerToken, Instant now, Duration lease) {
        // 한 문장으로 조건을 확인하고 가져간다. 새 소유자일 때만 fencing token을 올린다.
        int updated = jdbc.sql("UPDATE resource_lease SET "
                        + "fencing_token = fencing_token + IF(owner_token <=> ?, 0, 1), owner_token = ?, lease_until = ? "
                        + "WHERE resource_type = ? AND resource_id = " + GLOBAL
                        + " AND (owner_token IS NULL OR owner_token = ? OR lease_until IS NULL OR lease_until <= ?)")
                .params(ownerToken, ownerToken, utc(now.plus(lease)), resourceType, ownerToken, utc(now))
                .update();
        if (updated != 1) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(jdbc.sql("SELECT fencing_token FROM resource_lease WHERE resource_type = ? AND resource_id = "
                        + GLOBAL)
                .param(resourceType)
                .query(Long.class)
                .single());
    }

    @Override
    public boolean isHeldBy(String resourceType, String ownerToken, Instant now) {
        return jdbc.sql("SELECT COUNT(*) FROM resource_lease WHERE resource_type = ? AND resource_id = " + GLOBAL
                        + " AND owner_token = ? AND lease_until > ?")
                .params(resourceType, ownerToken, utc(now))
                .query(Integer.class)
                .single() == 1;
    }

    @Override
    public void release(String resourceType, String ownerToken) {
        jdbc.sql("UPDATE resource_lease SET owner_token = NULL, lease_until = NULL WHERE resource_type = ? "
                        + "AND resource_id = " + GLOBAL + " AND owner_token = ?")
                .params(resourceType, ownerToken)
                .update();
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
