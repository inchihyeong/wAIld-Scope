package com.waildscope.backend.domain.detection.dto;

import java.math.BigDecimal;

/**
 * CSV 한 줄. 정본은 docs/API_SPEC.md 5.10.
 *
 * <p><b>{@code detectedAt} 은 문자열이다.</b> 요청 {@code tz} 기준 지역 시각으로 DB 에서
 * 이미 변환해 온 값이라 서버가 다시 손대지 않는다 — 연구자가 엑셀에서 바로 쓰는 값이다.
 * ({@code LocalDateTime} 으로 받으면 Jackson 이 UTC 로 직렬화해 되돌려 놓는다)
 */
public record DetectionExportRow(
        Long id,
        String detectedAt,
        String robotName,
        String species,
        String nameKo,
        String scientificName,
        BigDecimal confidence,
        String verificationStatus,
        BigDecimal lat,
        BigDecimal lng,
        String individualLabel
) {
}
