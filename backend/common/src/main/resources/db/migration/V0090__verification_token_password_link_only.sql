-- 가입과 메일을 없앴다 (ADR 0036). 일회용 토큰은 운영자가 내는 비밀번호 설정 링크(PASSWORD_RESET)뿐이다.
-- 이메일 확인 토큰은 더 쓸 곳이 없으므로 지우고, 용도 제약을 좁힌다.
DELETE FROM verification_token WHERE purpose = 'EMAIL_VERIFICATION';

ALTER TABLE verification_token DROP CHECK ck_verification_token_purpose;

ALTER TABLE verification_token
    ADD CONSTRAINT ck_verification_token_purpose CHECK (purpose IN ('PASSWORD_RESET'));
