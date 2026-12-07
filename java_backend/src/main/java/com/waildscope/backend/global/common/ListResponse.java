package com.waildscope.backend.global.common;

import java.util.List;

/**
 * 페이징 없는 목록 응답 — `{"items": [...]}`. (API_SPEC.md 0.1)
 * <p>
 * 감지처럼 무한히 쌓이는 목록은 페이지 정보가 붙은 다른 형태를 쓴다. 섞지 말 것.
 */
public record ListResponse<T>(List<T> items) {

    public static <T> ListResponse<T> of(List<T> items) {
        return new ListResponse<>(items);
    }
}
