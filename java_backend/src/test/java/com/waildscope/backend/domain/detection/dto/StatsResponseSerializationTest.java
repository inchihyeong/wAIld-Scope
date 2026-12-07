package com.waildscope.backend.domain.detection.dto;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 응답 <b>모양</b>이 계약과 맞는지 본다. 값이 맞아도 필드가 하나 더 붙거나
 * 날짜가 배열로 나가면 프론트 차트가 그대로 깨진다.
 */
class StatsResponseSerializationTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** null 로 남겨두면 프론트가 "비교군 없음" 과 "비교군 0건" 을 구분할 수 없다. */
    @Test
    @DisplayName("compareCount 가 null 이면 필드 자체가 빠진다")
    void omitsNullCompareCount() {
        String json = objectMapper.writeValueAsString(new HourlyStatsResponse(
                "Asia/Seoul", List.of(new HourlyStatsResponse.HourBucket(0, 32, null))));

        assertThat(json).doesNotContain("compareCount");
        assertThat(json).contains("\"hour\":0", "\"count\":32");
    }

    @Test
    @DisplayName("compare=true 면 0 이어도 필드가 나간다")
    void keepsZeroCompareCount() {
        String json = objectMapper.writeValueAsString(new HourlyStatsResponse(
                "Asia/Seoul", List.of(new HourlyStatsResponse.HourBucket(0, 32, 0L))));

        assertThat(json).contains("\"compareCount\":0");
    }

    /** 배열([2026,10,1])로 나가면 차트 X축이 통째로 깨진다. */
    @Test
    @DisplayName("trend 의 date 는 yyyy-MM-dd 문자열이다")
    void serializesTrendDateAsIsoString() {
        StatsSummaryResponse response = new StatsSummaryResponse(
                5, 11, new BigDecimal("0.1250"), new BigDecimal("0.9412"), 1,
                new StatsSummaryResponse.TopSpecies("water_deer", 5, new BigDecimal("1.0000")),
                new BigDecimal("0.6200"), 3, "Asia/Seoul",
                List.of(new StatsSummaryResponse.TrendPoint(LocalDate.of(2026, 10, 1), 5)));

        String json = objectMapper.writeValueAsString(response);

        assertThat(json).contains("\"date\":\"2026-10-01\"");
    }

    /** 0건이어도 카드가 그려져야 한다 — null 이면 프론트가 분기를 하나 더 타야 한다. */
    @Test
    @DisplayName("0건이면 topSpecies 만 null 이고 나머지 숫자는 남는다")
    void keepsZeroValuesWhenEmpty() {
        StatsSummaryResponse response = new StatsSummaryResponse(
                0, 0, null, BigDecimal.ZERO, 0, null, BigDecimal.ZERO, 0, "Asia/Seoul", List.of());

        String json = objectMapper.writeValueAsString(response);

        assertThat(json).contains("\"detectionCount\":0", "\"topSpecies\":null",
                "\"detectionCountDelta\":null");
    }
}
