package com.kharmine.core.api;

import com.kharmine.core.web.RequestIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;

/** 응답 봉투 만들기 (REST_API 1.5). */
public final class ApiResponses {

    private ApiResponses() {
    }

    /** 목록 응답의 data. 마지막 페이지면 nextCursor는 null. */
    public record Page<T>(List<T> items, String nextCursor) {
    }

    /** 본문에 돌려줄 값이 없는 접수·처리 응답. */
    public record Empty() {
    }

    public static <T> ApiResponse<T> of(T data, HttpServletRequest request) {
        return new ApiResponse<>(data, new ApiResponse.Meta(RequestIdFilter.current(request)));
    }

    public static ApiResponse<Empty> empty(HttpServletRequest request) {
        return of(new Empty(), request);
    }

    public static <T> ApiResponse<Page<T>> page(List<T> items, HttpServletRequest request) {
        return of(new Page<>(List.copyOf(items), null), request);
    }
}
