package com.kharmine.core.api;

/** 성공 응답 봉투 (REST_API 1.5). */
public record ApiResponse<T>(T data, Meta meta) {

    public record Meta(String requestId) {
    }
}
