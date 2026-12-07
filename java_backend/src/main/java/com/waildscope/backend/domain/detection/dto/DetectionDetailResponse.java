package com.waildscope.backend.domain.detection.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 감지 상세. 정본은 docs/API_SPEC.md 5.3.
 *
 * <p>목록({@link DetectionSummaryResponse})과 나눈 이유는 상세 모달이 목록에 없는 값
 * ({@code detectionConfidence} · {@code durationMs} · 이미지 크기 · 검수 이력)을 쓰기 때문이다.
 * 목록 응답에 다 넣으면 200건마다 안 쓰는 필드가 따라간다.
 *
 * <p><b>고도·GPS오차·방위각·bbox 는 없다.</b> 센서가 없거나(고도·오차·방위) 좌표계가
 * 맞지 않아(bbox — 받는 이미지가 이미 crop 이다) 영구 제외다.
 * 대신 {@code durationMs}("1.8초간 관측")·{@code detectionConfidence}·온습도로 밀도를 채운다.
 *
 * @param species             표시용. 정정했으면 정정값
 * @param originalSpecies     AI 원본. 정정 전후를 나란히 보여줄 때 쓴다
 * @param detectionConfidence 젯슨의 "동물일 확률". 종 신뢰도와 다른 값이고, 낮으면 오탐 후보다
 */
public record DetectionDetailResponse(
        Long id,
        String robotUid,
        String robotName,
        String species,
        String originalSpecies,
        BigDecimal confidence,
        BigDecimal detectionConfidence,
        String verificationStatus,
        DetectionVerificationResponse.Verifier verifiedBy,
        LocalDateTime verifiedAt,
        BigDecimal lat,
        BigDecimal lng,
        BigDecimal temperature,
        BigDecimal humidity,
        /**
         * 크롭된 대표 이미지 1장의 **presigned GET URL**. 축소본은 받지 않는다.
         * 버킷이 퍼블릭 차단이라 이 URL 은 유효 시간이 지나면 열리지 않는다.
         */
        String imageUrl,
        Integer imageWidth,
        Integer imageHeight,
        Integer durationMs,
        Individual individual,
        LocalDateTime detectedAt,
        LocalDateTime createdAt
) {

    /** 개체 미지정이면 {@code null}. 개체 식별은 2차라 1차에서는 항상 비어 있다. */
    public record Individual(Long id, String label, String nickname) {
    }

    /**
     * 매퍼가 돌려주는 평평한 행을 응답 모양으로 접는다.
     * 중첩 객체를 MyBatis {@code resultMap} 으로 만들면 XML 이 커지고,
     * 이 프로젝트는 record + {@code resultType} 으로 통일돼 있다.
     */
    /**
     * @param imageUrl 서명이 끝난 URL. 행에 담긴 {@code imageKey} 를 여기서 대체한다 —
     *                 서명 대상을 인자로 강제해서 "빠뜨리고 키를 그대로 내보내는" 실수를 막는다.
     */
    public static DetectionDetailResponse from(Row row, String imageUrl) {
        return new DetectionDetailResponse(
                row.id(), row.robotUid(), row.robotName(),
                row.species(), row.originalSpecies(),
                row.confidence(), row.detectionConfidence(),
                row.verificationStatus(),
                row.verifiedById() == null
                        ? null
                        : new DetectionVerificationResponse.Verifier(row.verifiedById(), row.verifiedByName()),
                row.verifiedAt(),
                row.lat(), row.lng(), row.temperature(), row.humidity(),
                imageUrl, row.imageWidth(), row.imageHeight(),
                row.durationMs(),
                row.individualId() == null
                        ? null
                        : new Individual(row.individualId(), row.individualLabel(), row.individualNickname()),
                row.detectedAt(), row.createdAt());
    }

    /** 조회 결과 1행. 팀 검증에 쓰는 {@code teamId} 를 함께 싣는다 — 응답에는 나가지 않는다. */
    public record Row(
            Long id,
            Long teamId,
            String robotUid,
            String robotName,
            String species,
            String originalSpecies,
            BigDecimal confidence,
            BigDecimal detectionConfidence,
            String verificationStatus,
            Long verifiedById,
            String verifiedByName,
            LocalDateTime verifiedAt,
            BigDecimal lat,
            BigDecimal lng,
            BigDecimal temperature,
            BigDecimal humidity,
            /** DB 에 저장된 S3 객체 키. 서명 전이라 이대로 내보내면 안 된다. */
            String imageKey,
            Integer imageWidth,
            Integer imageHeight,
            Integer durationMs,
            Long individualId,
            String individualLabel,
            String individualNickname,
            LocalDateTime detectedAt,
            LocalDateTime createdAt
    ) {
    }
}
