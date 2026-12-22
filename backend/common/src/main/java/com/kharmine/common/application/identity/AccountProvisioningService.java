package com.kharmine.common.application.identity;

import com.kharmine.common.application.iam.AuditLog;
import com.kharmine.common.application.iam.IamStore;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.domain.identity.EmailAddress;
import com.kharmine.common.domain.identity.Nickname;
import com.kharmine.common.domain.identity.PasswordPolicy;
import com.kharmine.common.domain.identity.UserAccount;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 이메일 확인 절차 없이 계정을 만드는 내부 경로. 로컬 데모 데이터와 최초 관리자 지정에만 쓴다
 * (admin SPEC A9). HTTP로 노출하지 않는다. 비밀번호는 호출자가 환경변수·대화형 입력으로 받아 넘긴다.
 */
@Service
public class AccountProvisioningService {

    public record Provisioned(UUID userId, boolean created) {
    }

    private final UserAccountStore users;
    private final IamStore iam;
    private final PasswordHasher hasher;
    private final AuditLog audit;
    private final Ids ids;
    private final Clock clock;

    public AccountProvisioningService(
            UserAccountStore users, IamStore iam, PasswordHasher hasher, AuditLog audit, Ids ids, Clock clock) {
        this.users = users;
        this.iam = iam;
        this.hasher = hasher;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    /**
     * 같은 이메일이 이미 있으면 그대로 두고(비밀번호·닉네임을 바꾸지 않는다) 그 계정을 돌려준다.
     * {@code operator}면 관리자 그룹에도 넣는다.
     */
    @Transactional
    public Provisioned ensureActiveUser(String rawEmail, String rawNickname, String password, boolean operator) {
        iam.lockGuard();
        EmailAddress email = EmailAddress.parse(rawEmail);
        Optional<UserAccount> existing = users.findByEmailNormalized(email.normalized());
        UserAccount user;
        boolean created = existing.isEmpty();
        if (created) {
            PasswordPolicy.validate(password);
            user = users.insert(
                    ids.next(), email, hasher.hash(password), Nickname.parse(rawNickname), AccountStatus.ACTIVE);
            iam.addMember(iam.findGroupByCode(Permissions.GROUP_MEMBERS).orElseThrow().id(), user.id(),
                    clock.instant());
        } else {
            user = existing.get();
        }
        if (operator) {
            var operators = iam.findGroupByCode(Permissions.GROUP_OPERATORS).orElseThrow();
            if (iam.addMember(operators.id(), user.id(), clock.instant())) {
                users.bumpAuthorizationVersion(user.id());
                audit.success(null, "IAM_BOOTSTRAP_OPERATOR", "USER", user.id().toString(),
                        "최초 관리자 지정(초기화 절차)", null, null, Map.of("group", operators.code()));
            }
        }
        return new Provisioned(user.id(), created);
    }
}
