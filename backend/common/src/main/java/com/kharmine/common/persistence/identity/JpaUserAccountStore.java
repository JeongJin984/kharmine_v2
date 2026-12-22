package com.kharmine.common.persistence.identity;

import com.kharmine.common.application.identity.UserAccountStore;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.domain.identity.EmailAddress;
import com.kharmine.common.domain.identity.Nickname;
import com.kharmine.common.domain.identity.UserAccount;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Repository;

/** {@link UserAccountStore}의 JPA 구현. 같은 트랜잭션의 명시적 SQL이 최신 값을 보도록 변경은 바로 flush한다. */
@Repository
class JpaUserAccountStore implements UserAccountStore {

    private final AppUserJpaRepository users;
    private final PublicProfileJpaRepository profiles;
    private final Ids ids;
    private final Clock clock;

    JpaUserAccountStore(AppUserJpaRepository users, PublicProfileJpaRepository profiles, Ids ids, Clock clock) {
        this.users = users;
        this.profiles = profiles;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public Optional<UserAccount> findById(UUID id) {
        return users.findById(id).map(this::toDomain);
    }

    @Override
    public Optional<UserAccount> findByEmailNormalized(String emailNormalized) {
        return users.findByEmailNormalized(emailNormalized).map(this::toDomain);
    }

    @Override
    public boolean existsByNicknameNormalized(String nicknameNormalized) {
        return users.existsByNicknameNormalized(nicknameNormalized);
    }

    @Override
    public UserAccount insert(
            UUID id, EmailAddress email, String passwordHash, Nickname nickname, AccountStatus status) {
        Instant now = clock.instant();
        AppUserEntity user = users.saveAndFlush(new AppUserEntity(
                id, now, email.value(), email.normalized(), passwordHash, nickname.normalized(), status));
        profiles.saveAndFlush(new PublicProfileEntity(ids.next(), id, nickname.value(), now));
        return toDomain(user, nickname.value());
    }

    @Override
    public void changeStatus(UUID id, AccountStatus status) {
        AppUserEntity user = require(id);
        user.changeStatus(status, clock.instant());
        users.saveAndFlush(user);
    }

    @Override
    public void changePasswordHash(UUID id, String passwordHash) {
        AppUserEntity user = require(id);
        user.changePasswordHash(passwordHash, clock.instant());
        users.saveAndFlush(user);
    }

    @Override
    public void eraseCredentials(UUID id) {
        AppUserEntity user = require(id);
        user.eraseCredentials(clock.instant());
        users.saveAndFlush(user);
    }

    @Override
    public UserAccount changeNickname(UUID id, int expectedVersion, Nickname nickname) {
        AppUserEntity user = require(id);
        if (user.getVersion() != expectedVersion) {
            throw versionConflict();
        }
        Instant now = clock.instant();
        PublicProfileEntity profile = profiles.findByUserId(id).orElseThrow(JpaUserAccountStore::notFound);
        try {
            user.changeNicknameNormalized(nickname.normalized(), now);
            profile.changeNickname(nickname.value(), now);
            profiles.saveAndFlush(profile);
            return toDomain(users.saveAndFlush(user), nickname.value());
        } catch (ObjectOptimisticLockingFailureException e) {
            throw versionConflict();
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.NICKNAME_CONFLICT, "이미 사용 중인 닉네임입니다.");
        }
    }

    @Override
    public void recordLogin(UUID id, Instant at) {
        users.recordLogin(id, at);
    }

    @Override
    public void bumpAuthorizationVersion(UUID id) {
        users.bumpAuthorizationVersion(id);
    }

    private AppUserEntity require(UUID id) {
        return users.findById(id).orElseThrow(JpaUserAccountStore::notFound);
    }

    private UserAccount toDomain(AppUserEntity user) {
        String nickname = profiles.findByUserId(user.getId()).map(PublicProfileEntity::getNickname).orElse("");
        return toDomain(user, nickname);
    }

    private static UserAccount toDomain(AppUserEntity user, String nickname) {
        return new UserAccount(
                user.getId(),
                user.getEmail(),
                user.getEmailNormalized(),
                user.getPasswordHash(),
                nickname,
                user.getAccountStatus(),
                user.getCommunityRestrictedUntil(),
                user.getAuthorizationVersion(),
                user.getVersion(),
                user.getCreatedAt());
    }

    private static DomainException versionConflict() {
        return new DomainException(
                ErrorCode.VERSION_CONFLICT, "다른 곳에서 먼저 바뀌었습니다. 최신 내용을 확인한 뒤 다시 시도해 주세요.");
    }

    private static DomainException notFound() {
        return new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다.");
    }
}
