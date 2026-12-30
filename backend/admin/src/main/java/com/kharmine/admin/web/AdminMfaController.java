package com.kharmine.admin.web;

import com.kharmine.admin.security.AdminMfaPolicy;
import com.kharmine.admin.web.support.AdminForms;
import com.kharmine.admin.web.support.QrCode;
import com.kharmine.common.application.operator.OperatorService;
import com.kharmine.common.application.identity.AdminMfaService;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.security.AuthenticatedOperator;
import com.kharmine.common.security.Reauthentication;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * 2단계 인증 확인·등록 (admin WEB 2.1, ADR 0018). 등록은 비밀번호를 다시 확인한 뒤에만 한다.
 * 이미 등록했으면 코드를 확인한 세션만 다시 등록할 수 있다.
 */
@Controller
@ConditionalOnBooleanProperty("kharmine.admin.mfa.required")
class AdminMfaController {

    private static final String PENDING_SECRET = "kharmine.mfaPendingSecret";
    private static final String SETUP = "/admin/mfa/setup";

    private final AdminMfaService mfa;
    private final AdminMfaPolicy policy;
    private final OperatorService operators;
    private final Clock clock;

    AdminMfaController(AdminMfaService mfa, AdminMfaPolicy policy, OperatorService operators, Clock clock) {
        this.mfa = mfa;
        this.policy = policy;
        this.operators = operators;
        this.clock = clock;
    }

    @GetMapping("/admin/mfa")
    String form(@AuthenticationPrincipal AuthenticatedOperator user, HttpServletRequest request, Model model) {
        if (!mfa.isEnrolled(user.operatorId())) {
            return "redirect:" + SETUP;
        }
        boolean verified = !policy.isPending(request.getSession(false));
        model.addAttribute("verified", verified);
        if (verified) {
            model.addAttribute("recoveryCodesLeft", mfa.unusedRecoveryCodes(user.operatorId()));
        }
        return "admin/mfa";
    }

    @PostMapping("/admin/mfa")
    String verify(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @RequestParam(required = false) String code,
            HttpServletRequest request,
            HttpServletResponse response,
            RedirectAttributes flash,
            Model model) {
        try {
            OptionalInt recoveryCodesLeft = mfa.verify(user.operatorId(), code, AdminForms.requestId(request));
            AdminMfaPolicy.markVerified(request.getSession());
            if (recoveryCodesLeft.isPresent()) {
                flash.addFlashAttribute("flashInfo", "복구 코드를 썼습니다. 남은 코드 " + recoveryCodesLeft.getAsInt()
                        + "개. 휴대폰을 바꿨다면 다시 등록해 주세요.");
                return "redirect:/admin/mfa";
            }
            return "redirect:/admin";
        } catch (DomainException e) {
            fail(e, response, model);
            model.addAttribute("verified", false);
            return "admin/mfa";
        }
    }

    @GetMapping(SETUP)
    String setupForm(@AuthenticationPrincipal AuthenticatedOperator user, HttpServletRequest request, Model model) {
        String refused = refuseSetup(user.operatorId(), request);
        return refused != null ? refused : showSetup(user.operatorId(), request.getSession(), model);
    }

    /**
     * 복구 코드는 이 응답에만 있다. 리다이렉트하면 세션(DB)에 평문으로 남으므로 여기서는 바로 그린다.
     * 새로고침하면 확인용 비밀이 이미 없어 다시 등록되지 않는다.
     */
    @PostMapping(SETUP)
    String setup(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @RequestParam(required = false) String code,
            HttpServletRequest request,
            HttpServletResponse response,
            Model model) {
        String refused = refuseSetup(user.operatorId(), request);
        if (refused != null) {
            return refused;
        }
        HttpSession session = request.getSession();
        if (!(session.getAttribute(PENDING_SECRET) instanceof byte[] pending)) {
            return "redirect:/admin/mfa";
        }
        try {
            List<String> codes = mfa.enroll(user.operatorId(), pending, code, !policy.isPending(session), session.getId(),
                    AdminForms.requestId(request));
            session.removeAttribute(PENDING_SECRET);
            AdminMfaPolicy.markVerified(session);
            model.addAttribute("recoveryCodes", codes);
            return "admin/mfa-recovery-codes";
        } catch (DomainException e) {
            fail(e, response, model);
            return showSetup(user.operatorId(), session, model);
        }
    }

    private String refuseSetup(UUID userId, HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (policy.isPending(session) && mfa.isEnrolled(userId)) {
            return "redirect:/admin/mfa";
        }
        if (!Reauthentication.isRecent(session, clock)) {
            return "redirect:/admin/reauthenticate?returnTo=" + SETUP;
        }
        return null;
    }

    private String showSetup(UUID userId, HttpSession session, Model model) {
        String key = session.getAttribute(PENDING_SECRET) instanceof byte[] pending
                ? mfa.manualKey(userId, pending).orElse(null)
                : null;
        if (key == null) {
            byte[] created = mfa.newPendingSecret(userId);
            session.setAttribute(PENDING_SECRET, created);
            key = mfa.manualKey(userId, created).orElseThrow();
        }
        String label = "Kharmine:" + operators.current(userId).orElseThrow().name();
        model.addAttribute("manualKey", key.replaceAll("(.{4})(?=.)", "$1 "));
        model.addAttribute("qr", QrCode.of("otpauth://totp/"
                + URLEncoder.encode(label, StandardCharsets.UTF_8).replace("+", "%20")
                + "?secret=" + key + "&issuer=Kharmine"));
        return "admin/mfa-setup";
    }

    private static void fail(DomainException e, HttpServletResponse response, Model model) {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        model.addAttribute("errorMessage", e.getMessage());
        model.addAttribute("errorCode", e.code().name());
    }
}
