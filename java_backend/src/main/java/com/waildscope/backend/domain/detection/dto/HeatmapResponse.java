package com.waildscope.backend.domain.detection.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 히트맵 격자. 정본은 docs/API_SPEC.md 5.9.
 *
 * <p><b>{@code truncated} 가 없다.</b> 잘린 데이터로 밀도를 그리면
 * "동물이 적은 곳" 과 "잘려나간 곳" 이 화면에서 구분되지 않는다.
 * 그래서 상한을 두는 대신 {@code precision} 으로 격자를 굵게 만들어 셀 수를 줄인다.
 *
 * @param maxCount 가장 진한 셀의 값. 프론트가 색 농도를 정규화하는 분모다 —
 *                 없으면 클라이언트가 전체를 훑어 최댓값을 다시 구해야 한다.
 */
public record HeatmapResponse(List<Cell> cells, long maxCount) {

    public record Cell(BigDecimal lat, BigDecimal lng, long count) {
    }
}
