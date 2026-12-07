package com.waildscope.backend.domain.gold.controller;

import com.waildscope.backend.domain.gold.dto.GoldDateRange;
import com.waildscope.backend.domain.gold.dto.GoldItemsResponse;
import com.waildscope.backend.domain.gold.dto.SpeciesSummaryRow;
import com.waildscope.backend.domain.gold.service.GoldQueryService;
import com.waildscope.backend.domain.gold.vo.SpeciesSummaryGroupBy;
import com.waildscope.backend.global.common.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * Gold 기반 종 통계. 화면 요구는 docs/CORE_AI_GOLD_API_HANDOFF.md 2.1.
 *
 * <p><b>{@code DetectionStatsController} 와 경로 앞부분이 같지만 데이터 출처가 다르다.</b>
 * 저긴 우리 {@code detections} 를 그때그때 집계하고, 여긴 Core AI 가 만들어 보낸 스냅샷을 읽는다.
 * 그래서 <b>두 API 의 숫자가 완전히 같지는 않다</b> — 스냅샷은 하루 한 번 갱신되고,
 * 오탐 제외 같은 우리 쪽 검수 결과가 반영돼 있지 않다. 화면에서 나란히 놓지 말 것.
 *
 * <p>★ <b>기간이 시각이 아니라 날짜다.</b> Gold 의 {@code observed_date} 는 Core AI 가 이미
 * KST 로 끊어 놓은 발생일이라 우리가 다시 변환하면 하루가 밀린다 ({@link GoldDateRange} 참고).
 * {@code tz} 파라미터가 없는 이유이기도 하다.
 */
@RestController
@RequestMapping("/api/v1/stats")
@RequiredArgsConstructor
public class GoldSpeciesStatsController {

    private final GoldQueryService goldQueryService;

    /**
     * 종별 관측 요약.
     *
     * @param from     KST 발생일, 양끝 포함. 생략하면 최근 7일
     * @param groupBy  {@code species}(기본) · {@code date} · {@code device}.
     *                 고르지 않은 축은 응답에서 {@code null} 이다
     * @param robotUid 특정 로봇만. 핸드오프의 {@code deviceId} 자리인데 <b>REST 경로 규약에 맞춰
     *                 {@code robotUid} 로 받는다</b> — 변환은 서버가 한다
     */
    @GetMapping("/species-summary")
    public ApiResponse<GoldItemsResponse<SpeciesSummaryRow>> speciesSummary(
            @AuthenticationPrincipal Long userId,
            @RequestParam Long teamId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String species,
            @RequestParam(required = false) String robotUid,
            @RequestParam(required = false) String groupBy) {

        return ApiResponse.success(goldQueryService.speciesSummary(
                teamId, userId, GoldDateRange.of(from, to), species, robotUid,
                SpeciesSummaryGroupBy.from(groupBy)));
    }
}
