package com.waildscope.backend.domain.detection.dto;

import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;

import java.math.BigDecimal;

/**
 * 지도 화면 경계. 마커(5.8)와 히트맵(5.9)이 같이 쓴다.
 *
 * <p><b>뒤집힌 경계를 통과시키면 안 된다.</b> {@code BETWEEN} 이 조용히 0건을 주고
 * 사용자는 "이 영역엔 데이터가 없다" 고 읽는다 — 예외가 안 나는 종류의 오류다.
 */
public record GeoBounds(
        BigDecimal minLat,
        BigDecimal maxLat,
        BigDecimal minLng,
        BigDecimal maxLng
) {

    private static final BigDecimal LAT_MIN = new BigDecimal("-90");
    private static final BigDecimal LAT_MAX = new BigDecimal("90");
    private static final BigDecimal LNG_MIN = new BigDecimal("-180");
    private static final BigDecimal LNG_MAX = new BigDecimal("180");

    public static GeoBounds of(BigDecimal minLat, BigDecimal maxLat,
                               BigDecimal minLng, BigDecimal maxLng) {
        requirePresent(minLat, maxLat, minLng, maxLng);
        requireRange(minLat, LAT_MIN, LAT_MAX, "위도");
        requireRange(maxLat, LAT_MIN, LAT_MAX, "위도");
        requireRange(minLng, LNG_MIN, LNG_MAX, "경도");
        requireRange(maxLng, LNG_MIN, LNG_MAX, "경도");

        if (minLat.compareTo(maxLat) >= 0) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "minLat 은 maxLat 보다 작아야 합니다.");
        }
        // 날짜변경선(경도 180도)을 걸치면 minLng > maxLng 가 되는데, 그 경우 경계가 두 구간으로
        // 쪼개져 단순 BETWEEN 으로 안 잡힌다. 조사 지역이 국내라 실제로 걸릴 일은 없다.
        if (minLng.compareTo(maxLng) >= 0) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "minLng 은 maxLng 보다 작아야 합니다. (날짜변경선을 걸치는 영역은 지원하지 않습니다)");
        }
        return new GeoBounds(minLat, maxLat, minLng, maxLng);
    }

    private static void requirePresent(BigDecimal... bounds) {
        for (BigDecimal bound : bounds) {
            if (bound == null) {
                throw new BusinessException(ErrorCode.INVALID_INPUT,
                        "지도 경계(minLat·maxLat·minLng·maxLng)는 모두 필요합니다.");
            }
        }
    }

    private static void requireRange(BigDecimal value, BigDecimal min, BigDecimal max, String name) {
        if (value.compareTo(min) < 0 || value.compareTo(max) > 0) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, name + " 범위를 벗어났습니다: " + value);
        }
    }
}
