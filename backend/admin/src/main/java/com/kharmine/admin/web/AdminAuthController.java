package com.kharmine.admin.web;

import com.kharmine.common.application.operator.OperatorAuthenticationService;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.identity.OperatorAccount;
import com.kharmine.common.security.AuthenticatedOperator;
import com.kharmine.common.security.ClientInfo;
import com.kharmine.common.security.Reauthentication;
import com.kharmine.common.security.OperatorSessionLogin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * 운영자 로그인·로그아웃·재인증 (admin WEB 2.1, ADR 0039). 운영자 계정으로만 로그인한다. 서비스 회원 계정과
 * 세션은 통하지 않는다(실패 문구·요청 제한·세션 회전 규칙은 같다). 변경은 폼 POST 뒤 리다이렉트한다.
 */
@Controller
class AdminAuthController {

    private final OperatorAuthenticationService authentication;
    private final OperatorSessionLogin sessionLogin;
    private final Clock clock;

    AdminAuthController(OperatorAuthenticationService authentication, OperatorSessionLogin sessionLogin, Clock clock) {
        this.authentication = authentication;
        this.sessionLogin = sessionLogin;
        this.clock = clock;
    }

    @GetMapping("/admin/login")
    String loginForm(@AuthenticationPrincipal AuthenticatedOperator user) {
        return user == null ? "admin/login" : "redirect:/admin";
    }

    @PostMapping("/admin/login")
    String login(
            @RequestParam(required = false) String email,
            @RequestParam(required = false) String password,
            HttpServletRequest request,
            HttpServletResponse response,
            Model model) {
        try {
            OperatorAccount user = authentication.login(email, password, ClientInfo.ip(request));
            sessionLogin.establish(request, response, user);
            return "redirect:/admin";
        } catch (DomainException e) {
            // 비밀번호는 다시 채우지 않는다. 이메일도 화면에 되돌려 주지 않는다.
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            model.addAttribute("errorMessage", e.getMessage());
            model.addAttribute("errorCode", e.code().name());
            return "admin/login";
        }
    }

    @PostMapping("/admin/logout")
    String logout(HttpServletRequest request) {
        sessionLogin.logout(request);
        return "redirect:/admin/login";
    }

    @GetMapping("/admin/reauthenticate")
    String reauthenticateForm(@RequestParam(required = false) String returnTo, Model model) {
        model.addAttribute("returnTo", ReturnTo.safe(returnTo));
        return "admin/reauthenticate";
    }

    @PostMapping("/admin/reauthenticate")
    String reauthenticate(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @RequestParam(required = false) String password,
            @RequestParam(required = false) String returnTo,
            HttpServletRequest request,
            HttpServletResponse response,
            Model model) {
        String target = ReturnTo.safe(returnTo);
        try {
            authentication.verifyPassword(user.operatorId(), password);
            Reauthentication.mark(request.getSession(), clock);
            return "redirect:" + target;
        } catch (DomainException e) {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            model.addAttribute("returnTo", target);
            model.addAttribute("errorMessage", e.getMessage());
            model.addAttribute("errorCode", e.code().name());
            return "admin/reauthenticate";
        }
    }
}
