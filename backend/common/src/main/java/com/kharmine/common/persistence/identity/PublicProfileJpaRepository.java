package com.kharmine.common.persistence.identity;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface PublicProfileJpaRepository extends JpaRepository<PublicProfileEntity, UUID> {

    Optional<PublicProfileEntity> findByUserId(UUID userId);
}
