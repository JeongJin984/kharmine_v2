package com.kharmine.core.web;

import com.kharmine.common.domain.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** 공통 오류 코드의 HTTP 상태·기본 문구 (REST_API 3장). */
public final class ErrorMessages {

    private ErrorMessages() {
    }

    public static HttpStatus status(ErrorCode code) {
        return switch (code) {
            case AUTHENTICATION_REQUIRED -> HttpStatus.UNAUTHORIZED;
            case FORBIDDEN, CSRF_INVALID -> HttpStatus.FORBIDDEN;
            case RESOURCE_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case PROVIDER_NOT_IMPLEMENTED -> HttpStatus.NOT_IMPLEMENTED;
            case INVALID_REQUEST -> HttpStatus.BAD_REQUEST;
            case INTERNAL_ERROR -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }

    public static String defaultMessage(ErrorCode code) {
        return switch (code) {
            case AUTHENTICATION_REQUIRED -> "로그인이 필요합니다.";
            case FORBIDDEN -> "이 기능을 사용할 권한이 없습니다.";
            case CSRF_INVALID -> "요청을 확인하지 못했습니다. 화면을 새로 고친 뒤 다시 시도해 주세요.";
            case RESOURCE_NOT_FOUND -> "요청한 항목을 찾을 수 없습니다.";
            case PROVIDER_NOT_IMPLEMENTED -> "이 시세 제공자는 아직 연동되지 않았습니다.";
            case INVALID_REQUEST -> "요청 형식이 올바르지 않습니다.";
            case INTERNAL_ERROR -> "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.";
        };
    }
}
