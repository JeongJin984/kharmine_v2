package com.kharmine.admin.web.support;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** 경로의 ID. 형식이 틀리면 "없는 항목"과 같이 404로 본다. */
public final class AdminIds {

    private AdminIds() {
    }

    public static UUID parse(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw notFound();
        }
    }

    public static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    /** 쪽 번호. 없거나 이상하면 1. */
    public static int page(String value) {
        try {
            return Math.max(1, Math.min(Integer.parseInt(value), 10_000));
        } catch (NumberFormatException | NullPointerException e) {
            return 1;
        }
    }
}
