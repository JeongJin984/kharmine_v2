package com.kharmine.common.domain.error;

import java.util.Map;
import java.util.Objects;

/** 업무 규칙 위반. 메시지와 details에 비밀값·금융 원본 데이터를 넣지 않는다. */
public class DomainException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final ErrorCode code;
    private final transient Map<String, String> details;

    public DomainException(ErrorCode code, String message) {
        this(code, message, Map.of());
    }

    public DomainException(ErrorCode code, String message, Map<String, String> details) {
        super(message);
        this.code = Objects.requireNonNull(code, "code");
        this.details = Map.copyOf(details);
    }

    public ErrorCode code() {
        return code;
    }

    public Map<String, String> details() {
        return details == null ? Map.of() : details;
    }
}
