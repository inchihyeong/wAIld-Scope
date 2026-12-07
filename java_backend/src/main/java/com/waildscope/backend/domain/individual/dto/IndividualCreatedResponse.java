package com.waildscope.backend.domain.individual.dto;

/**
 * 개체 생성 응답 (6.2).
 *
 * <p>{@code seenCount} 는 {@code detectionId} 를 함께 보냈으면 1, 아니면 0 이다.
 */
public record IndividualCreatedResponse(
        Long id,
        String species,
        String label,
        String nickname,
        long seenCount
) {
}
