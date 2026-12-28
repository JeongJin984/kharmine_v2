package com.kharmine.common.persistence.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

/** public_profile (DB 2장). 사용자와 1:1. */
@Entity
@Table(name = "public_profile")
public class PublicProfileEntity {

    static final String VISIBLE = "VISIBLE";

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private int version;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "nickname", nullable = false)
    private String nickname;

    @Column(name = "visibility_status", nullable = false, length = 32)
    private String visibilityStatus;

    protected PublicProfileEntity() {
    }

    PublicProfileEntity(UUID id, UUID userId, String nickname, Instant now) {
        this.id = id;
        this.userId = userId;
        this.nickname = nickname;
        this.visibilityStatus = VISIBLE;
        this.createdAt = now;
        this.updatedAt = now;
    }

    String getNickname() {
        return nickname;
    }

    void changeNickname(String nickname, Instant now) {
        this.nickname = nickname;
        this.updatedAt = now;
    }
}
