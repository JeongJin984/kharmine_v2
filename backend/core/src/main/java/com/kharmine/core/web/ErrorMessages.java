package com.kharmine.core.web;

import com.kharmine.common.domain.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** 오류 코드의 HTTP 상태·기본 문구 (REST_API 3장). */
public final class ErrorMessages {

    private ErrorMessages() {
    }

    public static HttpStatus status(ErrorCode code) {
        return switch (code) {
            case AUTHENTICATION_REQUIRED, INVALID_CREDENTIALS -> HttpStatus.UNAUTHORIZED;
            case FORBIDDEN, CSRF_INVALID, REAUTHENTICATION_REQUIRED, EMAIL_NOT_VERIFIED, ACCOUNT_SUSPENDED ->
                HttpStatus.FORBIDDEN;
            case RESOURCE_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case LAST_IAM_ADMIN_REQUIRED, NICKNAME_CONFLICT, IDEMPOTENCY_KEY_REUSED, JOB_ALREADY_RUNNING, INVALID_JOB_STATE,
                    ACCOUNT_ARCHIVED, ACCOUNT_KIND_MISMATCH, ALLOCATION_CONFLICT, PORTFOLIO_ARCHIVED, TAG_CONFLICT ->
                HttpStatus.CONFLICT;
            case VERSION_CONFLICT -> HttpStatus.PRECONDITION_FAILED;
            case PRECONDITION_REQUIRED -> HttpStatus.PRECONDITION_REQUIRED;
            case TOKEN_INVALID, ACCOUNT_LIMIT_EXCEEDED, BROKER_CREDENTIALS_REJECTED, NEGATIVE_HOLDING, NEGATIVE_CASH, ALLOCATION_EXCEEDED,
                    NO_ELIGIBLE_TARGETS,
                    TARGET_WEIGHT_SUM_INVALID, UNSUPPORTED_ASSET_BASIS, HISTORICAL_INPUT_UNAVAILABLE, REPORT_INVALID,
                    REPORT_LIMIT_EXCEEDED, TAG_LIMIT_EXCEEDED, PORTFOLIO_LIMIT_EXCEEDED, AI_KEY_LIMIT_EXCEEDED ->
                HttpStatus.UNPROCESSABLE_CONTENT;
            case RATE_LIMITED -> HttpStatus.TOO_MANY_REQUESTS;
            case PROVIDER_NOT_IMPLEMENTED -> HttpStatus.NOT_IMPLEMENTED;
            case INVALID_REQUEST -> HttpStatus.BAD_REQUEST;
            case INTERNAL_ERROR, REPORT_INTEGRITY_FAILED -> HttpStatus.INTERNAL_SERVER_ERROR;
            case REPORT_STORAGE_UNAVAILABLE, BROKER_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
    }

    public static String defaultMessage(ErrorCode code) {
        return switch (code) {
            case AUTHENTICATION_REQUIRED -> "로그인이 필요합니다.";
            case INVALID_CREDENTIALS -> "이메일 또는 비밀번호가 올바르지 않습니다.";
            case FORBIDDEN -> "이 기능을 사용할 권한이 없습니다.";
            case CSRF_INVALID -> "요청을 확인하지 못했습니다. 화면을 새로 고친 뒤 다시 시도해 주세요.";
            case REAUTHENTICATION_REQUIRED -> "비밀번호를 다시 확인해 주세요.";
            case EMAIL_NOT_VERIFIED -> "비밀번호를 아직 정하지 않은 계정입니다. 관리자에게 설정 링크를 요청해 주세요.";
            case ACCOUNT_SUSPENDED -> "이용이 정지된 계정입니다.";
            case RESOURCE_NOT_FOUND -> "요청한 항목을 찾을 수 없습니다.";
            case LAST_IAM_ADMIN_REQUIRED -> "권한을 관리할 수 있는 관리자가 한 명은 남아 있어야 합니다.";
            case NICKNAME_CONFLICT -> "이미 사용 중인 닉네임입니다.";
            case IDEMPOTENCY_KEY_REUSED -> "같은 요청 키로 다른 내용을 보낼 수 없습니다.";
            case JOB_ALREADY_RUNNING -> "같은 작업이 이미 진행 중입니다.";
            case INVALID_JOB_STATE -> "지금 작업 상태에서는 할 수 없는 동작입니다.";
            case ACCOUNT_ARCHIVED -> "보관된 계좌에는 거래를 입력할 수 없습니다.";
            case ACCOUNT_LIMIT_EXCEEDED -> "활성 계좌는 20개까지 만들 수 있습니다.";
            case BROKER_CREDENTIALS_REJECTED -> "증권사가 키를 받아들이지 않았습니다. 앱키와 시크릿키를 확인해 주세요.";
            case BROKER_UNAVAILABLE -> "증권사에서 잔고를 받지 못했습니다. 잠시 후 다시 시도해 주세요.";
            case NEGATIVE_HOLDING -> "보유 수량보다 많이 줄일 수 없습니다.";
            case NEGATIVE_CASH -> "현금이 부족해 저장할 수 없습니다.";
            case NO_ELIGIBLE_TARGETS -> "실행할 대상이 없습니다.";
            case ALLOCATION_CONFLICT -> "이미 다른 포트폴리오에 배정된 자산입니다.";
            case ALLOCATION_EXCEEDED -> "배정한 수량이 보유보다 많습니다.";
            case ACCOUNT_KIND_MISMATCH -> "실물 계좌와 가상 계좌의 자산은 한 포트폴리오에 함께 담을 수 없습니다.";
            case PORTFOLIO_ARCHIVED -> "보관된 포트폴리오는 바꿀 수 없습니다.";
            case TAG_CONFLICT -> "같은 이름의 태그가 이미 있습니다.";
            case TARGET_WEIGHT_SUM_INVALID -> "목표 비중의 합계는 100%여야 합니다.";
            case UNSUPPORTED_ASSET_BASIS -> "평가할 수 없는 자산입니다.";
            case HISTORICAL_INPUT_UNAVAILABLE -> "그 시점의 자료가 없어 다시 계산할 수 없습니다.";
            case REPORT_INVALID -> "리포트 내용을 확인해 주세요.";
            case REPORT_LIMIT_EXCEEDED -> "포트폴리오마다 추가 리포트는 100개까지 만들 수 있습니다.";
            case TAG_LIMIT_EXCEEDED -> "태그 수 한도를 넘었습니다.";
            case PORTFOLIO_LIMIT_EXCEEDED -> "포트폴리오는 20개까지 만들 수 있습니다.";
            case AI_KEY_LIMIT_EXCEEDED -> "AI 연결 키는 5개까지 만들 수 있습니다.";
            case REPORT_INTEGRITY_FAILED -> "리포트 파일을 확인하지 못해 본문을 표시할 수 없습니다.";
            case REPORT_STORAGE_UNAVAILABLE -> "리포트 저장소에 연결할 수 없습니다. 잠시 후 다시 시도하세요.";
            case VERSION_CONFLICT -> "다른 곳에서 먼저 바뀌었습니다. 최신 내용을 확인한 뒤 다시 시도해 주세요.";
            case PRECONDITION_REQUIRED -> "변경하려는 버전을 함께 보내야 합니다.";
            case TOKEN_INVALID -> "링크가 만료되었거나 이미 사용되었습니다. 관리자에게 새 링크를 요청해 주세요.";
            case RATE_LIMITED -> "시도가 너무 많습니다. 잠시 후 다시 시도해 주세요.";
            case PROVIDER_NOT_IMPLEMENTED -> "이 시세 제공자는 아직 연동되지 않았습니다.";
            case INVALID_REQUEST -> "요청 형식이 올바르지 않습니다.";
            case INTERNAL_ERROR -> "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.";
        };
    }
}
