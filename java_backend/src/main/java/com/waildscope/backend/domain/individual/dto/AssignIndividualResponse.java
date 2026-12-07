package com.waildscope.backend.domain.individual.dto;

/**
 * 감지-개체 연결 결과 (6.4). 해제했으면 {@code individualId}·{@code individualLabel} 이 모두 null 이다.
 */
public record AssignIndividualResponse(
        Long detectionId,
        Long individualId,
        String individualLabel
) {
}
