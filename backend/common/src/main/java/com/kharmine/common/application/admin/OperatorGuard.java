package com.kharmine.common.application.admin;

import com.kharmine.common.application.iam.IamStore;
import com.kharmine.common.application.operator.OperatorAccountStore;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.identity.AccountStatus;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 운영 유스케이스의 공통 검사. 화면 접근 규칙과 별개로 유스케이스가 직접 권한을 다시 확인한다(메뉴·URL 규칙이 빠져도
 * 막히도록). 사유는 모든 운영 변경에 필수다 (admin SPEC A3·A4).
 */
@Component
public class OperatorGuard {

    public static final int REASON_MAX_LENGTH = 1000;

    private final IamStore iam;
    private final OperatorAccountStore operators;

    public OperatorGuard(IamStore iam, OperatorAccountStore operators) {
        this.iam = iam;
        this.operators = operators;
    }

    /** 활성 운영자 계정이고 그 권한이 있어야 한다(회원 계정은 통하지 않는다, ADR 0039). 작업자의 전체 권한을 돌려준다. */
    public Set<String> require(UUID actorId, String permission) {
        boolean active = operators.findById(actorId).filter(o -> o.status() == AccountStatus.ACTIVE).isPresent();
        Set<String> permissions = active ? iam.permissionsOfOperator(actorId) : Set.of();
        if (!permissions.contains(permission)) {
            throw new DomainException(ErrorCode.FORBIDDEN, "이 기능을 사용할 권한이 없습니다.");
        }
        return permissions;
    }

    public static String reason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "사유를 입력해 주세요.", java.util.Map.of("field", "reason"));
        }
        String clean = reason.strip();
        if (clean.length() > REASON_MAX_LENGTH) {
            throw new DomainException(
                    ErrorCode.INVALID_REQUEST, "사유는 " + REASON_MAX_LENGTH + "자 이하로 입력해 주세요.",
                    java.util.Map.of("field", "reason"));
        }
        return clean;
    }

    public static DomainException notFound() {
        return new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다.");
    }
}
