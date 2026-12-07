package com.waildscope.backend.domain.individual.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 개체 병합 요청 (6.5). 경로의 개체를 {@code targetIndividualId} 로 합친다 —
 * <b>남는 쪽이 target</b> 이다.
 */
public record MergeIndividualRequest(
        @NotNull Long targetIndividualId
) {
}
