package com.kharmine.core.api;

import com.kharmine.common.domain.error.ErrorCode;
import java.util.Map;

/** 오류 응답 봉투 (REST_API 1.5). 스택트레이스·SQL·비밀값을 넣지 않는다. */
public record ApiErrorResponse(Error error, ApiResponse.Meta meta) {

    public record Error(ErrorCode code, String message, Map<String, String> details) {
    }

    public static ApiErrorResponse of(ErrorCode code, String message, Map<String, String> details, String requestId) {
        return new ApiErrorResponse(new Error(code, message, Map.copyOf(details)), new ApiResponse.Meta(requestId));
    }
}
