package com.kharmine.common.application.ops;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 운영(APP_ENV=prod)과 스테이징(APP_ENV=stage)에서 안전하지 않은 설정이면 시작을 막는다 (AT-57·122, ARCH 6장).
 * DB에 연결하기 전에 검사한다.
 *
 * <p>환경은 넷이다. {@code local}·{@code test}는 이 컴퓨터에서 쓰는 개발 환경, {@code stage}는 서버에 올려 내부에서
 * 확인하는 환경(ADR 0037), {@code prod}는 운영이다. 스테이징은 비밀값 다루는 규칙이 운영과 같고(키는 파일로만, 개발 계정
 * 없음), https·출시 게이트·실제 시세·2단계 인증만 요구하지 않는다.
 * APP_ENV가 없거나 모르는 값이어도 막는다(운영 서버에서 설정을 빠뜨리면 로컬로 취급되는 일이 없게).
 * 메시지에는 사유 코드만 넣고 설정값은 넣지 않는다.
 */
@Component
public class ProductionReadinessGuard implements BeanFactoryPostProcessor, EnvironmentAware {

    static final Set<String> ENVIRONMENTS = Set.of("local", "test", "stage", "prod");

    private static final int MIN_SECRET_LENGTH = 16;
    private static final Set<String> DEFAULT_SECRETS = Set.of(
            "admin", "administrator", "password", "changeme", "change-me", "secret", "root", "test", "kharmine",
            "kharmine_app", "__generate__");

    private Environment environment;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        List<String> problems = problems(environment);
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Startup blocked by the readiness guard: " + String.join(", ", problems));
        }
    }

    static List<String> problems(Environment env) {
        String appEnv = env.getProperty("APP_ENV", "");
        if (!ENVIRONMENTS.contains(appEnv)) {
            return List.of("APP_ENV_INVALID");
        }
        List<String> problems = new ArrayList<>();
        if ("local".equals(appEnv) || "test".equals(appEnv)) {
            // 약관 승인(GATE-02·05) 전의 실제 시세는 본인·내부 확인용이다. 개발 환경은 이 컴퓨터에서만 본다.
            // 서버에 올려 내부에서 확인하려면 스테이징(APP_ENV=stage)으로 띄운다.
            if (!"MOCK".equals(env.getProperty("MARKET_DATA_PROVIDER", "MOCK"))
                    && !isLoopback(env.getProperty("APP_PUBLIC_ORIGIN", "http://localhost"))) {
                problems.add("LIVE_MARKET_DATA_NOT_APPROVED_FOR_PUBLIC_ORIGIN");
            }
            // 사용자의 증권사 키를 받는 화면이다. 법률·약관 검토(GATE-13) 전에는 이 컴퓨터에서만 연다.
            if (accountImportEnabled(env) && !isLoopback(env.getProperty("APP_PUBLIC_ORIGIN", "http://localhost"))) {
                problems.add("ACCOUNT_IMPORT_NOT_APPROVED");
            }
            return problems;
        }
        boolean production = "prod".equals(appEnv);
        // 아래부터는 서버에 올린 환경(스테이징·운영)에 함께 적용한다. 스테이징의 실제 시세는 막지 않는다:
        // 가입 화면이 없어 계정은 운영자가 만든 내부 확인자뿐이다(ADR 0036·0037).
        if (production && ("MOCK".equals(env.getProperty("MARKET_DATA_PROVIDER", "MOCK"))
                || "MOCK".equals(env.getProperty("MARKET_DATA_MODE", "")))) {
            problems.add("MOCK_MARKET_DATA");
        }
        if (accountImportEnabled(env)) {
            problems.add("ACCOUNT_IMPORT_NOT_APPROVED");
        }
        if (production && !"true".equals(env.getProperty("ADMIN_MFA_REQUIRED"))) {
            problems.add("ADMIN_MFA_NOT_REQUIRED");
        }
        String dbPassword = env.getProperty("spring.datasource.password", "");
        if (dbPassword.length() < MIN_SECRET_LENGTH || DEFAULT_SECRETS.contains(dbPassword.toLowerCase(Locale.ROOT))
                || dbPassword.equals(env.getProperty("spring.datasource.username"))) {
            problems.add("DEFAULT_OR_WEAK_DB_PASSWORD");
        }
        if (present(env, "DEV_SEED_USER_PASSWORD") || present(env, "BOOTSTRAP_ADMIN_PASSWORD")) {
            problems.add("DEVELOPMENT_ACCOUNT_CONFIGURED");
        }
        // 키는 값이 아니라 비밀 저장소 참조로만, S3는 IAM 역할로만 받는다.
        if (present(env, "MARKET_DATA_APP_KEY") || present(env, "MARKET_DATA_APP_SECRET")
                || present(env, "LS_SEC_APP_KEY") || present(env, "LS_SEC_APP_SECRET")
                || present(env, "ADMIN_MFA_SECRET_KEY")
                || present(env, "AWS_SECRET_ACCESS_KEY")) {
            problems.add("PLAINTEXT_KEY_CONFIGURED");
        }
        if (present(env, "REPORT_STORAGE_ENDPOINT")) {
            problems.add("LOCAL_REPORT_STORAGE_ENDPOINT");
        }
        if (!production) {
            // 스테이징은 http로도 띄운다(jay 2026-12-30). https·보안 쿠키·출시 게이트는 운영에서만 요구한다.
            return problems;
        }
        if (!env.getProperty("server.servlet.session.cookie.secure", Boolean.class, true)) {
            problems.add("INSECURE_SESSION_COOKIE");
        }
        if (!env.getProperty("APP_PUBLIC_ORIGIN", "").startsWith("https://")) {
            problems.add("PUBLIC_ORIGIN_NOT_HTTPS");
        }
        if (!"true".equals(env.getProperty("PRODUCTION_READINESS_APPROVED"))) {
            problems.add("RELEASE_GATES_NOT_APPROVED");
        }
        return problems;
    }

    private static boolean accountImportEnabled(Environment env) {
        return !"false".equalsIgnoreCase(env.getProperty("ACCOUNT_IMPORT_ENABLED", "false").strip());
    }

    private static boolean isLoopback(String origin) {
        try {
            String host = java.net.URI.create(origin).getHost();
            return "localhost".equals(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean present(Environment env, String name) {
        return !env.getProperty(name, "").isBlank();
    }
}
