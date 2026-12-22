package com.kharmine.common.domain.identity;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;

/** 비밀번호 12~128자. 앞뒤 공백을 떼거나 변환하지 않는다 (SPEC 5장). */
public final class PasswordPolicy {

    public static final int MIN_LENGTH = 12;
    public static final int MAX_LENGTH = 128;

    private PasswordPolicy() {
    }

    public static void validate(String password) {
        int length = password == null ? 0 : password.codePointCount(0, password.length());
        if (length < MIN_LENGTH || length > MAX_LENGTH) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "비밀번호는 12~128자여야 합니다.");
        }
    }
}
