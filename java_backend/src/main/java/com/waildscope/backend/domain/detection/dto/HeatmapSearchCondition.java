package com.waildscope.backend.domain.detection.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 히트맵 조회 조건. 정본은 docs/API_SPEC.md 5.9.
 *
 * @param precision 좌표를 몇 자리에서 반올림해 묶을지. 기본 4(≈11m)이고 프론트가 줌에 따라 3~5를 쓴다.
 *                  <b>키울수록 격자가 잘게 쪼개져 셀 수가 는다</b> — 자릿수를 충분히 키우면
 *                  격자 하나에 관측 하나라 집계가 무의미해지고 응답만 커진다. 그래서 상한을 둔다.
 */
public record HeatmapSearchCondition(
        Long teamId,
        GeoBounds bounds,
        LocalDateTime from,
        LocalDateTime to,
        String species,
        int precision
) {

    private static final int DEFAULT_PRECISION = 4;
    private static final int MIN_PRECISION = 0;
    private static final int MAX_PRECISION = 6;

    public static HeatmapSearchCondition of(Long teamId,
                                            BigDecimal minLat, BigDecimal maxLat,
                                            BigDecimal minLng, BigDecimal maxLng,
                                            LocalDateTime from, LocalDateTime to,
                                            String species, Integer precision) {
        return new HeatmapSearchCondition(
                teamId,
                GeoBounds.of(minLat, maxLat, minLng, maxLng),
                from, to, species,
                clampPrecision(precision));
    }

    private static int clampPrecision(Integer precision) {
        if (precision == null) {
            return DEFAULT_PRECISION;
        }
        return Math.max(MIN_PRECISION, Math.min(precision, MAX_PRECISION));
    }
}
