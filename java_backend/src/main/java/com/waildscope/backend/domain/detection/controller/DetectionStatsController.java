package com.waildscope.backend.domain.detection.controller;

import com.waildscope.backend.domain.detection.dto.HourlyStatsResponse;
import com.waildscope.backend.domain.detection.dto.SpeciesStatsResponse;
import com.waildscope.backend.domain.detection.dto.StatsPeriod;
import com.waildscope.backend.domain.detection.dto.StatsSummaryResponse;
import com.waildscope.backend.domain.detection.service.DetectionStatsService;
import com.waildscope.backend.global.common.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/**
 * 감지 통계 API. 정본은 docs/API_SPEC.md 5.5~5.7.
 *
 * <p>기간({@code from}/{@code to})·타임존({@code tz}) 해석과 검증은 전부
 * {@link StatsPeriod#of} 한 곳에 있다. 세 엔드포인트가 같은 규칙을 써야
 * 카드의 증감률과 차트의 비교 계열이 같은 구간을 가리킨다.
 *
 * <p><b>{@code from}/{@code to} 는 UTC 다</b> (`2023-10-01T00:00:00Z`).
 * 반면 <b>집계 버킷은 {@code tz} 기준</b>이라 날짜·시각이 KST 로 끊긴다.
 */
@RestController
@RequestMapping("/api/v1/stats")
@RequiredArgsConstructor
public class DetectionStatsController {

    private final DetectionStatsService detectionStatsService;

    /** KPI 카드 + 스파크라인 (3장). */
    @GetMapping("/summary")
    public ApiResponse<StatsSummaryResponse> summary(
            @AuthenticationPrincipal Long userId,
            @RequestParam Long teamId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(required = false) String tz) {

        StatsPeriod period = StatsPeriod.of(teamId, from, to, tz, null);
        return ApiResponse.success(detectionStatsService.summary(period, userId));
    }

    /**
     * 시간대별 분포 (4장).
     *
     * @param compare {@code true} 면 직전 동일 길이 기간을 {@code compareCount} 로 함께 준다.
     *                범례는 "선택 기간 / 직전 기간" 이다 — "오늘/어제" 로 두면 기간 선택기와 모순된다.
     */
    @GetMapping("/hourly")
    public ApiResponse<HourlyStatsResponse> hourly(
            @AuthenticationPrincipal Long userId,
            @RequestParam Long teamId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(required = false) String tz,
            @RequestParam(required = false) String species,
            @RequestParam(defaultValue = "false") boolean compare) {

        StatsPeriod period = StatsPeriod.of(teamId, from, to, tz, species);
        return ApiResponse.success(detectionStatsService.hourly(period, compare, userId));
    }

    /** 종별 분포, 도넛 (5장). 버킷이 없어 {@code tz} 를 받지 않는다. */
    @GetMapping("/species")
    public ApiResponse<SpeciesStatsResponse> species(
            @AuthenticationPrincipal Long userId,
            @RequestParam Long teamId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to) {

        StatsPeriod period = StatsPeriod.of(teamId, from, to, null, null);
        return ApiResponse.success(detectionStatsService.species(period, userId));
    }
}
