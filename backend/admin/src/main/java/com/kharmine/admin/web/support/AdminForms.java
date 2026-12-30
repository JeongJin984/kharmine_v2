package com.kharmine.admin.web.support;

import com.kharmine.common.application.support.Idempotency;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.security.AuthenticatedOperator;
import com.kharmine.common.security.Reauthentication;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * Admin 폼 POST의 공통 처리 (admin ARCH 2장, WEB 1·3장).
 *
 * <ul>
 *   <li>재인증(R): 최근 5분 안에 비밀번호를 다시 확인하지 않았으면 처리하지 않고 재인증 화면으로 보낸 뒤 폼으로 돌아온다.</li>
 *   <li>일회용 제출 토큰: 폼마다 숨김 필드로 넣는다. 토큰 기록과 업무 변경을 한 트랜잭션에 넣어, 같은 토큰은 한 번만
 *       처리되고(동시에 두 번 눌러도) 두 번째 제출은 첫 처리 결과 화면으로 보낸다. 처리에 실패하면 기록도 롤백되어 같은
 *       폼을 고쳐 다시 낼 수 있다.</li>
 *   <li>결과는 리다이렉트(PRG) + flash 메시지. 오류는 메시지와 오류 코드를 flash로 보여 주고 폼 화면으로 돌아간다.
 *       버전 충돌이면 폼 화면이 최신 값으로 다시 그려진다.</li>
 * </ul>
 */
@Component
public class AdminForms {

    public static final String TOKEN_FIELD = "submitToken";
    private static final Pattern TOKEN = Pattern.compile("[0-9a-f-]{36}");
    private static final Duration TOKEN_LIFETIME = Duration.ofHours(24);

    /** 한 폼 처리의 설명. {@code formPage}는 오류가 났을 때 돌아갈 화면이다. */
    public record Submission(String formPage, boolean reauthenticationRequired, String successMessage) {

        public static Submission of(String formPage, String successMessage) {
            return new Submission(formPage, false, successMessage);
        }

        public static Submission reauthenticated(String formPage, String successMessage) {
            return new Submission(formPage, true, successMessage);
        }
    }

    private final Idempotency.Store tokens;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public AdminForms(Idempotency.Store tokens, PlatformTransactionManager transactionManager, Clock clock) {
        this.tokens = tokens;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** 폼 화면에 넣을 새 제출 토큰. */
    public static String newToken() {
        return UUID.randomUUID().toString();
    }

    /** 요청 추적 ID. 리버스 프록시가 붙인 값이 있으면 쓰고, 없으면 새로 만든다. */
    public static String requestId(HttpServletRequest request) {
        String header = request.getHeader("X-Request-Id");
        return header != null && header.matches("[A-Za-z0-9._-]{8,64}") ? header : UUID.randomUUID().toString();
    }

    /**
     * @param action 업무 처리. 성공하면 리다이렉트할 경로를 돌려준다.
     * @return 리다이렉트 view 이름
     */
    public String submit(
            AuthenticatedOperator user,
            HttpServletRequest request,
            String submitToken,
            Submission submission,
            RedirectAttributes flash,
            Supplier<String> action) {
        if (submission.reauthenticationRequired() && !Reauthentication.isRecent(request.getSession(false), clock)) {
            return toReauthentication(submission.formPage(), flash);
        }
        if (submitToken == null || !TOKEN.matcher(submitToken).matches()) {
            flash.addFlashAttribute("flashError", "폼이 만료되었습니다. 화면을 새로 열어 다시 제출해 주세요.");
            flash.addFlashAttribute("flashErrorCode", ErrorCode.INVALID_REQUEST.name());
            return "redirect:" + submission.formPage();
        }
        String scope = "admin-form:" + user.operatorId();
        String route = request.getRequestURI();
        try {
            Result result = transactions.execute(status -> {
                if (!tokens.tryInsert(scope, "POST", route, submitToken, "form",
                        clock.instant().plus(TOKEN_LIFETIME))) {
                    return new Result(tokens.find(scope, "POST", route, submitToken)
                            .map(Idempotency.Store.Existing::resultRef)
                            .orElse(null), true);
                }
                String target = action.get();
                tokens.saveResult(scope, "POST", route, submitToken, target);
                return new Result(target, false);
            });
            if (result.replayed()) {
                flash.addFlashAttribute("flashInfo", "이미 처리된 제출입니다. 다시 실행하지 않았습니다.");
                return "redirect:" + (result.target() == null ? submission.formPage() : result.target());
            }
            flash.addFlashAttribute("flashSuccess", submission.successMessage());
            return "redirect:" + result.target();
        } catch (DomainException e) {
            if (e.code() == ErrorCode.REAUTHENTICATION_REQUIRED) {
                return toReauthentication(submission.formPage(), flash);
            }
            flash.addFlashAttribute("flashError", e.code() == ErrorCode.VERSION_CONFLICT
                    ? "다른 사람이 먼저 바꿨습니다. 최신 값을 확인한 뒤 다시 제출해 주세요."
                    : e.getMessage());
            flash.addFlashAttribute("flashErrorCode", e.code().name());
            return "redirect:" + submission.formPage();
        }
    }

    private record Result(String target, boolean replayed) {
    }

    /**
     * 결과에 한 번만 보여 줄 비밀(일회용 링크)이 들어 있는 폼. 성공하면 리다이렉트하지 않고 바로 그린다.
     * 리다이렉트하면 flash가 세션(DB)에 평문으로 남기 때문이다. 재인증·일회용 제출 토큰·오류 처리는 {@link #submit}과 같다.
     * 같은 토큰을 다시 내면(새로고침) 다시 실행하지 않고 폼 화면으로 돌려보낸다. 그때 비밀은 다시 볼 수 없다.
     *
     * @param action 업무 처리. 돌려준 값을 {@code view}가 모델에 담고 화면 이름을 돌려준다.
     */
    public <T> String submitShowingOnce(
            AuthenticatedOperator user,
            HttpServletRequest request,
            String submitToken,
            Submission submission,
            RedirectAttributes flash,
            Supplier<T> action,
            Function<T, String> view) {
        if (submission.reauthenticationRequired() && !Reauthentication.isRecent(request.getSession(false), clock)) {
            return toReauthentication(submission.formPage(), flash);
        }
        if (submitToken == null || !TOKEN.matcher(submitToken).matches()) {
            flash.addFlashAttribute("flashError", "폼이 만료되었습니다. 화면을 새로 열어 다시 제출해 주세요.");
            flash.addFlashAttribute("flashErrorCode", ErrorCode.INVALID_REQUEST.name());
            return "redirect:" + submission.formPage();
        }
        String scope = "admin-form:" + user.operatorId();
        String route = request.getRequestURI();
        try {
            Optional<T> result = transactions.execute(status -> {
                if (!tokens.tryInsert(scope, "POST", route, submitToken, "form",
                        clock.instant().plus(TOKEN_LIFETIME))) {
                    return Optional.<T>empty();
                }
                T value = action.get();
                tokens.saveResult(scope, "POST", route, submitToken, submission.formPage());
                return Optional.of(value);
            });
            if (result == null || result.isEmpty()) {
                flash.addFlashAttribute("flashInfo", "이미 처리된 제출입니다. 다시 실행하지 않았습니다.");
                return "redirect:" + submission.formPage();
            }
            return view.apply(result.get());
        } catch (DomainException e) {
            if (e.code() == ErrorCode.REAUTHENTICATION_REQUIRED) {
                return toReauthentication(submission.formPage(), flash);
            }
            flash.addFlashAttribute("flashError", e.getMessage());
            flash.addFlashAttribute("flashErrorCode", e.code().name());
            return "redirect:" + submission.formPage();
        }
    }

    private static String toReauthentication(String formPage, RedirectAttributes flash) {
        flash.addFlashAttribute("flashError", "이 작업은 비밀번호를 다시 확인해야 합니다. 확인한 뒤 다시 제출해 주세요.");
        flash.addFlashAttribute("flashErrorCode", ErrorCode.REAUTHENTICATION_REQUIRED.name());
        return "redirect:/admin/reauthenticate?returnTo=" + URLEncoder.encode(formPage, StandardCharsets.UTF_8);
    }

    /** 숫자 버전 필드. 없거나 숫자가 아니면 입력 오류. */
    public static int version(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException | NullPointerException e) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "폼이 올바르지 않습니다. 화면을 새로 열어 주세요.");
        }
    }
}
