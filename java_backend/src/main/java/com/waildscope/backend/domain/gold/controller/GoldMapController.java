package com.waildscope.backend.domain.gold.controller;

import com.waildscope.backend.domain.gold.dto.GoldDateRange;
import com.waildscope.backend.domain.gold.dto.GoldItemsResponse;
import com.waildscope.backend.domain.gold.dto.SpeciesGridRow;
import com.waildscope.backend.domain.gold.service.GoldQueryService;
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
 * Gold 기반 지도 격자. 화면 요구는 docs/CORE_AI_GOLD_API_HANDOFF.md 2.2.
 *
 * <p><b>{@code GET /detections/heatmap} 을 대체하지 않는다.</b> 저건 우리 {@code detections} 의
 * 개별 좌표를 조회 시점에 반올림해 묶는 것이라 <b>임의 정밀도·임의 기간</b>이 되고,
 * 여기는 Core AI 가 만든 <b>0.01도 고정 격자</b>다. 대신 저쪽은 격자별 개체식별 비율을 못 준다 —
 * 우리 원본에 그 집계가 없다. 두 레이어는 목적이 다르니 골라 쓸 것.
 */
@RestController
@RequestMapping("/api/v1/map")
@RequiredArgsConstructor
public class GoldMapController {

    private final GoldQueryService goldQueryService;

    /**
     * 종별 관측 밀도 격자.
     *
     * <p>기간·장치·개체식별 상태를 가로질러 합친 값이라 <b>행 하나가 곧 지도 위 한 칸</b>이다.
     * 밀도 내림차순이라 상위 N개만 그려도 진한 칸부터 남는다.
     */
    @GetMapping("/species-grid")
    public ApiResponse<GoldItemsResponse<SpeciesGridRow>> speciesGrid(
            @AuthenticationPrincipal Long userId,
            @RequestParam Long teamId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String species,
            @RequestParam(required = false) String robotUid) {

        return ApiResponse.success(goldQueryService.speciesGrid(
                teamId, userId, GoldDateRange.of(from, to), species, robotUid));
    }
}
