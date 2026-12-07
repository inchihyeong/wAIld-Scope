package com.waildscope.backend.domain.detection.dto;

import java.time.LocalDateTime;

/**
 * 검수 결과. 정본은 docs/API_SPEC.md 5.4.
 *
 * @param species         표시·집계에 쓰는 종. 정정했으면 정정값이다
 * @param originalSpecies AI 원본. <b>지우지 않는다</b> — Core AI 재학습에 돌려줘야 한다
 * @param speciesCreated  이번 정정으로 <b>종 마스터에 새 행이 생겼는지</b>.
 *                        프론트는 종 마스터를 앱 시작 시 한 번 받아 캐시하는데,
 *                        새 종이 생기면 그 캐시가 낡는다 — 이 값이 {@code true} 면
 *                        {@code GET /species} 를 다시 받아야 새 종이 이름·색과 함께 보인다
 *                        (FE 리뷰 지적 11번, 캐시 무효화).
 */
public record DetectionVerificationResponse(
        Long id,
        String verificationStatus,
        String species,
        String originalSpecies,
        Verifier verifiedBy,
        LocalDateTime verifiedAt,
        boolean speciesCreated
) {

    /** 미검수로 되돌리면 {@code null} 이다. */
    public record Verifier(Long id, String name) {
    }
}
