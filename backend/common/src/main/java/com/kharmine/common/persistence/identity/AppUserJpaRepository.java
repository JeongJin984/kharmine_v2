package com.kharmine.common.persistence.identity;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface AppUserJpaRepository extends JpaRepository<AppUserEntity, UUID> {

    Optional<AppUserEntity> findByEmailNormalized(String emailNormalized);

    boolean existsByNicknameNormalized(String nicknameNormalized);

    /** 낙관적 잠금 버전은 올리지 않는다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update AppUserEntity u set u.lastLoginAt = :at where u.id = :id")
    int recordLogin(@Param("id") UUID id, @Param("at") Instant at);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update AppUserEntity u set u.authorizationVersion = u.authorizationVersion + 1 where u.id = :id")
    int bumpAuthorizationVersion(@Param("id") UUID id);
}
