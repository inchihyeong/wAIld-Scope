package com.waildscope.backend.domain.detection.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 지도 마커 조회 조건. 정본은 docs/API_SPEC.md 5.8.
 *
 * <p><b>기간 기본값(최근 7일)을 적용하지 않는다.</b> 0.5 의 적용 대상은
 * {@code /stats/*} · {@code /detections} · {@code /detections/export} 이고 지도는 빠져 있다.
 * 지도에 몰래 7일 필터가 걸리면 "예전 관측이 안 보인다" 는 버그로 읽힌다.
 * 대신 {@code limit} 이 상한을 잡는다.
 *
 * @param fetchLimit {@code limit + 1}. 한 건 더 떠 보고 넘치면 {@code truncated} 로 알린다 —
 *                   COUNT 쿼리를 따로 돌리지 않으려는 것이다.
 */
public record MapSearchCondition(
        Long teamId,
        GeoBounds bounds,
        LocalDateTime from,
        LocalDateTime to,
        String species,
        int limit,
        int fetchLimit
) {

    private static final int DEFAULT_LIMIT = 500;
    private static final int MAX_LIMIT = 2000;

    public static MapSearchCondition of(Long teamId,
                                        BigDecimal minLat, BigDecimal maxLat,
                                        BigDecimal minLng, BigDecimal maxLng,
                                        LocalDateTime from, LocalDateTime to,
                                        String species, Integer limit) {
        GeoBounds bounds = GeoBounds.of(minLat, maxLat, minLng, maxLng);
        int safeLimit = clampLimit(limit);

        return new MapSearchCondition(teamId, bounds, from, to, species, safeLimit, safeLimit + 1);
    }

    private static int clampLimit(Integer limit) {
        if (limit == null || limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }
}
