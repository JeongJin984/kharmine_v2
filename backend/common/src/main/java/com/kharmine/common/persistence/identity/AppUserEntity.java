package com.kharmine.common.persistence.identity;

import com.kharmine.common.domain.identity.AccountStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** app_user (DB 2장). */
@Entity
@Table(name = "app_user")
public class AppUserEntity {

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

    @Column(name = "email")
    private String email;

    @Column(name = "email_normalized")
    private String emailNormalized;

    @Column(name = "password_hash")
    private String passwordHash;

    @Column(name = "nickname_normalized", nullable = false)
    private String nicknameNormalized;

    // MySQL의 ENUM 타입이 아니라 VARCHAR + CHECK로 저장한다 (DB 1장).
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "account_status", nullable = false, length = 32)
    private AccountStatus accountStatus;

    @Column(name = "community_restricted_until")
    private Instant communityRestrictedUntil;

    @Column(name = "authorization_version", nullable = false)
    private int authorizationVersion;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    protected AppUserEntity() {
    }

    AppUserEntity(
            UUID id,
            Instant now,
            String email,
            String emailNormalized,
            String passwordHash,
            String nicknameNormalized,
            AccountStatus accountStatus) {
        this.id = id;
        this.createdAt = now;
        this.updatedAt = now;
        this.email = email;
        this.emailNormalized = emailNormalized;
        this.passwordHash = passwordHash;
        this.nicknameNormalized = nicknameNormalized;
        this.accountStatus = accountStatus;
    }

    UUID getId() {
        return id;
    }

    Instant getCreatedAt() {
        return createdAt;
    }

    int getVersion() {
        return version;
    }

    String getEmail() {
        return email;
    }

    String getEmailNormalized() {
        return emailNormalized;
    }

    String getPasswordHash() {
        return passwordHash;
    }

    AccountStatus getAccountStatus() {
        return accountStatus;
    }

    Instant getCommunityRestrictedUntil() {
        return communityRestrictedUntil;
    }

    int getAuthorizationVersion() {
        return authorizationVersion;
    }

    void changeStatus(AccountStatus status, Instant now) {
        this.accountStatus = status;
        this.updatedAt = now;
    }

    void eraseCredentials(Instant now) {
        this.email = null;
        this.emailNormalized = null;
        this.passwordHash = null;
        this.accountStatus = AccountStatus.WITHDRAWN;
        this.updatedAt = now;
    }

    void changePasswordHash(String hash, Instant now) {
        this.passwordHash = hash;
        this.updatedAt = now;
    }

    void changeNicknameNormalized(String normalized, Instant now) {
        this.nicknameNormalized = normalized;
        this.updatedAt = now;
    }
}
