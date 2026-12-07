package com.waildscope.backend.domain.detection.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 감지 목록 1행. 정본은 docs/API_SPEC.md 5.2.
 *
 * <p><b>{@code species} 는 표시용 확정값</b>이다 — 사람이 종을 고쳤으면 정정값이 들어온다
 * ({@code COALESCE(species_corrected, species)}). AI 가 원래 뭐라고 했는지는
 * {@code originalSpecies} 로 따로 준다. 둘이 다르면 화면에서 "AI: 너구리 → 고라니" 로 보여줄 수 있다.
 *
 * <p>국명·학명은 여기 없다. 프론트가 {@code GET /species} 로 마스터를 한 번 받아 캐시한다 —
 * 행마다 붙이면 목록 응답이 몇 배가 된다.
 *
 * <p>고도·GPS오차·방위각은 아예 필드가 없다. 로봇에 센서가 없어 항상 NULL 이라
 * 내려봐야 프론트가 쓸 수 없다.
 */
public record DetectionSummaryResponse(
        Long id,
        String robotUid,
        String robotName,

        /** 표시용 확정 종. 정정됐으면 정정값. */
        String species,
        /** AI 원본. {@code species} 와 다르면 사람이 고친 것이다. */
        String originalSpecies,
        BigDecimal confidence,
        String verificationStatus,

        BigDecimal lat,
        BigDecimal lng,

        BigDecimal temperature,
        BigDecimal humidity,

        /**
         * 이미 crop 이라 목록 썸네일로 그대로 쓴다. 별도 축소본은 받지 않는다.
         *
         * <p>⚠️ <b>매퍼가 채운 직후에는 S3 객체 키가 들어 있다.</b> 서비스가
         * {@link #withImageUrl}로 presigned URL 로 바꿔서 내보낸다 — 그 사이 창이 짧지만,
         * 빠뜨리면 키가 그대로 프론트에 나간다. {@code DetectionQueryServiceTest} 가 이걸 지킨다.
         */
        String imageUrl,

        Long individualId,
        String individualLabel,

        LocalDateTime detectedAt
) {

    /** 매퍼가 실어 온 객체 키를 조회 시점에 서명한 URL 로 교체한다. */
    public DetectionSummaryResponse withImageUrl(String resolvedUrl) {
        return new DetectionSummaryResponse(
                id, robotUid, robotName, species, originalSpecies, confidence, verificationStatus,
                lat, lng, temperature, humidity, resolvedUrl,
                individualId, individualLabel, detectedAt);
    }
}
