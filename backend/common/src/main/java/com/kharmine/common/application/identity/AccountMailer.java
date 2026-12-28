package com.kharmine.common.application.identity;

/** 계정 관련 메일 발송. 토큰 원문은 메일 본문에만 들어가고 로그에 남기지 않는다. */
public interface AccountMailer {

    void sendEmailVerification(String email, String token);

    void sendPasswordReset(String email, String token);
}
