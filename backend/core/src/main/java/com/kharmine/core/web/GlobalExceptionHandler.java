package com.kharmine.core.web;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.core.api.ApiErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** 모든 오류를 같은 봉투로 돌려준다 (REST_API 1.5). */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(DomainException.class)
    ResponseEntity<Object> handleDomain(DomainException ex, HttpServletRequest request) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(ErrorMessages.status(ex.code()));
        String retryAfter = ex.details().get("retryAfterSeconds");
        if (ex.code() == ErrorCode.RATE_LIMITED && retryAfter != null) {
            response.header(HttpHeaders.RETRY_AFTER, retryAfter);
        }
        return response
                .body(ApiErrorResponse.of(ex.code(), ex.getMessage(), ex.details(), RequestIdFilter.current(request)));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Object> handleUnexpected(Exception ex, HttpServletRequest request) {
        // 예외 메시지에는 입력값이 섞일 수 있어 종류만 남긴다. 원인은 requestId로 추적한다.
        log.error("Unhandled exception type={}", ex.getClass().getName());
        return body(ErrorCode.INTERNAL_ERROR, request);
    }

    /** Spring MVC 표준 예외(본문·쿼리 오류, 없는 경로 등). 프레임워크 메시지는 내보내지 않는다. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        ErrorCode code;
        if (statusCode.value() == 404) {
            code = ErrorCode.RESOURCE_NOT_FOUND;
        } else if (statusCode.is4xxClientError()) {
            code = ErrorCode.INVALID_REQUEST;
        } else {
            code = ErrorCode.INTERNAL_ERROR;
        }
        String requestId = request instanceof ServletWebRequest servlet
                ? RequestIdFilter.current(servlet.getRequest())
                : null;
        // 상태 코드는 원래 값을 유지한다(405·415 등).
        return ResponseEntity.status(statusCode)
                .headers(headers)
                .body(ApiErrorResponse.of(code, ErrorMessages.defaultMessage(code), Map.of(), requestId));
    }

    private static ResponseEntity<Object> body(ErrorCode code, HttpServletRequest request) {
        return ResponseEntity.status(ErrorMessages.status(code))
                .body(ApiErrorResponse.of(
                        code, ErrorMessages.defaultMessage(code), Map.of(), RequestIdFilter.current(request)));
    }
}
