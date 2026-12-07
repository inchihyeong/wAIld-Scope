package com.waildscope.backend.domain.gold.dto;

import java.math.BigDecimal;

/**
 * {@code GET /map/species-grid} 한 줄 — 0.01도 GPS 격자 하나의 밀도.
 * 원본은 Gold {@code daily_species_regions}.
 *
 * <p><b>이건 {@code GET /detections/heatmap} 과 다른 데이터다.</b> 저건 우리 {@code detections} 의
 * 개별 좌표를 조회 시점에 반올림해 묶은 것이고, 여기는 <b>Core AI 가 만든 격자 집계</b>다.
 * 우리 원본엔 격자 집계가 없어(핸드오프 2.2) 이 API 는 Gold 없이는 계산 자체가 불가능하다.
 *
 * <p>기간·장치·개체식별 상태를 가로질러 합친다 — 히트맵은 "이 칸에 몇 번" 만 필요하다.
 *
 * @param identifiedObservationCount {@code MATCHED}·{@code NEW} 관측 수. {@code observationCount}
 *                                   와의 차이가 곧 <b>개체를 특정하지 못한 관측</b>이다
 */
public record SpeciesGridRow(
        BigDecimal latitudeGrid,
        BigDecimal longitudeGrid,
        String species,
        long observationCount,
        long identifiedObservationCount
) {
}
