package com.waildscope.backend.domain.detection.dto;

import java.util.List;

/**
 * 종별 분포(도넛). 정본은 docs/API_SPEC.md 5.7.
 *
 * <p><b>서버는 종을 전부 준다.</b> "기타" 묶기는 프론트가 한다 — 묶는 기준이 바뀔 때
 * API 를 고치지 않아도 된다. 비율도 {@code count / total} 로 프론트가 계산한다.
 *
 * <p>이 목록은 {@code /stats/summary} 의 {@code speciesCount} · {@code topSpecies} 와
 * <b>같은 쿼리에서 나온다.</b> 따로 세면 WHERE 가 어긋나 두 화면의 "관측 N종" 이
 * 달라진다 (FE 리뷰 지적 9번).
 */
public record SpeciesStatsResponse(List<SpeciesCount> items, long total, int speciesCount) {

    /** {@code count} 내림차순으로 서버가 정렬해서 준다. 프론트 재정렬 없음. */
    public record SpeciesCount(String species, long count) {
    }
}
