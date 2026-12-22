package com.kharmine.admin.web.support;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;

/**
 * 화면(GET)에서 난 업무 오류를 오류 화면으로 바꾼다. 폼 POST의 오류는 {@link AdminForms}가 flash로 처리한다.
 * 메시지와 오류 코드만 보여 주고 내부 정보는 내지 않는다 (admin WEB 3장).
 */
@ControllerAdvice(basePackages = "com.kharmine.admin.web")
public class AdminErrorAdvice {

    @ExceptionHandler(DomainException.class)
    String domain(DomainException e, HttpServletResponse response, Model model) {
        if (e.code() == ErrorCode.RESOURCE_NOT_FOUND) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return "error/404";
        }
        response.setStatus(e.code() == ErrorCode.FORBIDDEN ? HttpServletResponse.SC_FORBIDDEN
                : HttpServletResponse.SC_BAD_REQUEST);
        model.addAttribute("errorCode", e.code().name());
        model.addAttribute("errorMessage", e.getMessage());
        return "admin/forbidden";
    }
}
