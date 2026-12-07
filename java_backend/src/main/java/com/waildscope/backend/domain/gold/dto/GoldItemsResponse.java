package com.waildscope.backend.domain.gold.dto;

import java.util.List;

/**
 * Gold 조회 응답의 공통 모양. {@code { snapshot, items }} 다.
 *
 * <p>핸드오프 문서(`CORE_AI_GOLD_API_HANDOFF.md` 2장)의 예시는 {@code items} 만 있지만
 * {@link GoldSnapshotMeta} 를 나란히 둔다 — 이유는 그쪽 주석에 적었다.
 *
 * <p><b>{@code snapshot} 이 {@code null} 이면 아직 스냅샷을 한 번도 못 받았다는 뜻</b>이고
 * 그때 {@code items} 는 빈 배열이다. "데이터가 없는 것" 과 "파이프라인이 아직 안 붙은 것" 을
 * 프론트가 구분할 수 있어야 빈 화면에 무엇을 띄울지 정할 수 있다.
 */
public record GoldItemsResponse<T>(GoldSnapshotMeta snapshot, List<T> items) {

    public static <T> GoldItemsResponse<T> of(GoldSnapshotMeta snapshot, List<T> items) {
        return new GoldItemsResponse<>(snapshot, items);
    }
}
