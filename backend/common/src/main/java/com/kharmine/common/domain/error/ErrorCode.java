package com.kharmine.common.domain.error;

/**
 * 오류 코드 (REST_API 3장). 마일스톤이 진행되며 해당 장의 코드를 추가한다.
 *
 * <p>{@link #INVALID_REQUEST}, {@link #INTERNAL_ERROR}는 REST_API 3장 표에 없는 잠정 코드다 (ADR 0005).
 */
public enum ErrorCode {
    AUTHENTICATION_REQUIRED,
    FORBIDDEN,
    CSRF_INVALID,
    RESOURCE_NOT_FOUND,
    PROVIDER_NOT_IMPLEMENTED,
    INVALID_REQUEST,
    INTERNAL_ERROR
}
