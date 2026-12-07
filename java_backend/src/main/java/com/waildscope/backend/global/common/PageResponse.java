package com.waildscope.backend.global.common;

import java.util.List;

/**
 * 페이징 목록 응답. 정본은 docs/API_SPEC.md 5.2.
 *
 * <p>감지처럼 무한히 쌓이는 목록에 쓴다. 페이지 정보가 없는 목록은 {@link ListResponse} 다 — 섞지 말 것.
 *
 * <p>{@code hasNext} 를 서버가 계산해 내려주는 이유: 프론트가 {@code page < totalPages - 1} 을
 * 직접 따지면 마지막 페이지 경계에서 off-by-one 이 나기 쉽고, 그 계산이 화면마다 중복된다.
 */
public record PageResponse<T>(
        List<T> items,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasNext
) {

    public static <T> PageResponse<T> of(List<T> items, int page, int size, long totalElements) {
        int totalPages = size == 0 ? 0 : (int) Math.ceil((double) totalElements / size);
        return new PageResponse<>(items, page, size, totalElements, totalPages, page + 1 < totalPages);
    }
}
