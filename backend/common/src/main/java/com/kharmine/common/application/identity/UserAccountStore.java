package com.kharmine.common.application.identity;

import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.domain.identity.EmailAddress;
import com.kharmine.common.domain.identity.Nickname;
import com.kharmine.common.domain.identity.UserAccount;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** 사용자 계정 저장소. 구현은 persistence 패키지. */
public interface UserAccountStore {

    Optional<UserAccount> findById(UUID id);

    Optional<UserAccount> findByEmailNormalized(String emailNormalized);

    boolean existsByNicknameNormalized(String nicknameNormalized);

    /** app_user와 public_profile을 함께 만든다. */
    UserAccount insert(UUID id, EmailAddress email, String passwordHash, Nickname nickname, AccountStatus status);

    void changeStatus(UUID id, AccountStatus status);

    void changePasswordHash(UUID id, String passwordHash);

    /** 탈퇴 완료: 이메일·비밀번호 해시를 비우고 WITHDRAWN으로 바꾼다. 닉네임은 풀지 않는다(사칭 방지, SPEC 5장). */
    void eraseCredentials(UUID id);

    /** 버전이 다르면 VERSION_CONFLICT, 닉네임이 겹치면 NICKNAME_CONFLICT. */
    UserAccount changeNickname(UUID id, int expectedVersion, Nickname nickname);

    /** 낙관적 잠금 버전을 올리지 않는다(로그인할 때마다 ETag가 바뀌지 않도록). */
    void recordLogin(UUID id, Instant at);

    /** 권한이 바뀐 사용자의 authorization_version을 올린다 (admin ARCH 1장). */
    void bumpAuthorizationVersion(UUID id);
}
