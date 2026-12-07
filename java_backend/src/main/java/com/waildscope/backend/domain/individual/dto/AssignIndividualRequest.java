package com.waildscope.backend.domain.individual.dto;

/**
 * 감지에 개체 지정 (6.4).
 *
 * <p><b>{@code null} 이 유효한 값이다</b> — 연결 해제를 뜻한다.
 * 그래서 {@code @NotNull} 을 걸지 않는다.
 */
public record AssignIndividualRequest(
        Long individualId
) {
}
