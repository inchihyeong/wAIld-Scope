package com.waildscope.backend.domain.individual.dto;

/**
 * 개체 병합 결과 (6.5).
 *
 * <p>{@code movedDetectionCount} 가 0 이어도 정상이다 — 감지가 하나도 안 붙은 개체를
 * 합칠 수 있다. 0 을 실패로 읽지 말 것.
 */
public record MergeIndividualResponse(
        Long mergedFrom,
        Long mergedInto,
        int movedDetectionCount
) {
}
