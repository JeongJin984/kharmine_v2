package com.kharmine.common.integrations.mail;

import com.kharmine.common.application.identity.AccountMailer;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/**
 * SMTP 발송(로컬은 Mailpit). 링크의 토큰은 URL 조각(#) 뒤에 둔다. 조각은 서버로 전송되지 않아
 * 접근 로그·프록시 로그에 토큰이 남지 않는다 (SPEC 5장).
 */
@Component
class SmtpAccountMailer implements AccountMailer {

    private final ObjectProvider<JavaMailSender> sender;
    private final String publicOrigin;
    private final String from;

    SmtpAccountMailer(
            ObjectProvider<JavaMailSender> sender,
            @Value("${APP_PUBLIC_ORIGIN:http://localhost:8088}") String publicOrigin,
            @Value("${MAIL_FROM:no-reply@kharmine.invalid}") String from) {
        this.sender = sender;
        this.publicOrigin = publicOrigin.endsWith("/")
                ? publicOrigin.substring(0, publicOrigin.length() - 1)
                : publicOrigin;
        this.from = from;
    }

    @Override
    public void sendEmailVerification(String email, String token) {
        send(email, "[Kharmine] 이메일 주소를 확인해 주세요", """
                Kharmine 가입을 마치려면 아래 링크를 눌러 이메일 주소를 확인해 주세요.
                링크는 24시간 동안 한 번만 쓸 수 있습니다.

                %s/verify-email#token=%s

                가입한 적이 없다면 이 메일은 무시하셔도 됩니다.
                """.formatted(publicOrigin, encode(token)));
    }

    @Override
    public void sendPasswordReset(String email, String token) {
        send(email, "[Kharmine] 비밀번호 재설정 안내", """
                아래 링크에서 새 비밀번호를 정할 수 있습니다.
                링크는 30분 동안 한 번만 쓸 수 있습니다.

                %s/password-reset#token=%s

                요청한 적이 없다면 이 메일은 무시하셔도 됩니다. 비밀번호는 바뀌지 않습니다.
                """.formatted(publicOrigin, encode(token)));
    }

    private void send(String to, String subject, String body) {
        JavaMailSender mailSender = sender.getIfAvailable();
        if (mailSender == null) {
            throw new IllegalStateException("Mail sender is not configured in this process.");
        }
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to);
        message.setSubject(subject);
        message.setText(body);
        mailSender.send(message);
    }

    private static String encode(String token) {
        return URLEncoder.encode(token, StandardCharsets.UTF_8);
    }
}
