package com.kharmine.common.application.identity;

import com.kharmine.common.application.iam.IamStore;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.domain.identity.Nickname;
import com.kharmine.common.domain.identity.PasswordPolicy;
import com.kharmine.common.domain.identity.UserAccount;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 본인 계정 조회·변경과 매 요청 상태 확인 (AUTH-06, INV-17). */
@Service
public class AccountService {

    /** 요청 한 건을 처리하는 동안의 계정 상태와 권한. */
    public record CurrentAccount(UUID userId, int authorizationVersion, Set<String> permissions) {
    }

    public record Profile(UserAccount account, Set<String> permissions) {
    }

    private final UserAccountStore users;
    private final IamStore iam;
    private final AuthenticationService authentication;
    private final PasswordHasher hasher;
    private final TransactionTemplate tx;

    public AccountService(
            UserAccountStore users, IamStore iam, AuthenticationService authentication, PasswordHasher hasher,
            TransactionTemplate tx) {
        this.users = users;
        this.iam = iam;
        this.authentication = authentication;
        this.hasher = hasher;
        this.tx = tx;
    }

    /** ACTIVE가 아니면 비어 있다. 정지·탈퇴 상태가 권한보다 우선한다. */
    @Transactional(readOnly = true)
    public Optional<CurrentAccount> currentAccount(UUID userId) {
        return users.findById(userId)
                .filter(account -> account.status() == AccountStatus.ACTIVE)
                .map(account -> new CurrentAccount(
                        account.id(), account.authorizationVersion(), iam.permissionsOf(account.id())));
    }

    @Transactional(readOnly = true)
    public Profile profile(UUID userId) {
        UserAccount account = users.findById(userId).orElseThrow(AccountService::notFound);
        return new Profile(account, iam.permissionsOf(userId));
    }

    @Transactional
    public Profile changeNickname(UUID userId, int expectedVersion, String rawNickname) {
        UserAccount updated = users.changeNickname(userId, expectedVersion, Nickname.parse(rawNickname));
        return new Profile(updated, iam.permissionsOf(userId));
    }

    public void changePassword(UUID userId, String currentPassword, String newPassword) {
        PasswordPolicy.validate(newPassword);
        authentication.verifyPassword(userId, currentPassword);
        String newHash = hasher.hash(newPassword);
        tx.executeWithoutResult(status -> users.changePasswordHash(userId, newHash));
    }

    private static DomainException notFound() {
        return new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다.");
    }
}
