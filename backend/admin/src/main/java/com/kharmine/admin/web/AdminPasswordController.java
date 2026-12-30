package com.kharmine.admin.web;

import com.kharmine.common.application.operator.OperatorProvisioningService;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * 운영자가 일회용 링크로 자기 비밀번호를 정하는 화면 (ADR 0039). 로그인 없이 열린다. 토큰은 주소의 조각(#) 뒤에 있어
 * 서버 로그에 남지 않고, 화면의 스크립트가 숨김 필드로 옮긴 뒤 주소에서 지운다. 토큰은 모델·세션·로그에 두지 않는다.
 */
@Controller
class AdminPasswordController {

    private final OperatorProvisioningService provisioning;

    AdminPasswordController(OperatorProvisioningService provisioning) {
        this.provisioning = provisioning;
    }

    @GetMapping("/admin/password")
    String form() {
        return "admin/password";
    }

    @PostMapping("/admin/password")
    String set(
            @RequestParam(required = false) String token,
            @RequestParam(required = false) String newPassword,
            @RequestParam(required = false) String confirmPassword,
            HttpServletResponse response,
            RedirectAttributes flash,
            Model model) {
        try {
            if (newPassword == null || !newPassword.equals(confirmPassword)) {
                throw new DomainException(ErrorCode.INVALID_REQUEST, "두 비밀번호가 서로 다릅니다.");
            }
            provisioning.setPassword(token, newPassword);
            flash.addFlashAttribute("passwordSet", true);
            return "redirect:/admin/login";
        } catch (DomainException e) {
            // 비밀번호는 다시 채우지 않는다. 토큰이 무효가 아니면 같은 링크로 다시 시도할 수 있게 숨김 필드에만 되돌린다.
            response.setStatus(422);
            model.addAttribute("errorMessage", e.getMessage());
            model.addAttribute("errorCode", e.code().name());
            model.addAttribute("retryToken", e.code() == ErrorCode.TOKEN_INVALID ? null : token);
            return "admin/password";
        }
    }
}
