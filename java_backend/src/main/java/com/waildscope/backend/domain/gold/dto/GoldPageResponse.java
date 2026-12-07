package com.waildscope.backend.domain.gold.dto;

import java.util.List;

/**
 * 페이징이 붙는 Gold 조회 응답 (임무 이력 하나뿐이다).
 *
 * <p>{@link com.waildscope.backend.global.common.PageResponse} 를 그대로 쓰지 않고 필드를 펼친
 * 이유는 <b>{@code snapshot} 을 나란히 두기 위해서</b>다. 감싸면 {@code data.page.items} 가 되어
 * 다른 Gold 응답({@code data.items})과 접근 경로가 달라진다.
 */
public record GoldPageResponse<T>(
        GoldSnapshotMeta snapshot,
        List<T> items,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasNext
) {

    public static <T> GoldPageResponse<T> of(GoldSnapshotMeta snapshot, List<T> items,
                                             int page, int size, long totalElements) {
        int totalPages = size == 0 ? 0 : (int) Math.ceil((double) totalElements / size);
        return new GoldPageResponse<>(snapshot, items, page, size, totalElements,
                totalPages, page + 1 < totalPages);
    }
}
