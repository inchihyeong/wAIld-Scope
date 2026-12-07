package com.waildscope.backend.domain.dashboard.controller;

import com.waildscope.backend.domain.dashboard.dto.DashboardResponse;
import com.waildscope.backend.domain.dashboard.service.DashboardService;
import com.waildscope.backend.global.common.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 홈 지표 API. 정본은 docs/API_SPEC.md 5.11.
 *
 * <p>기간 파라미터가 없다. 여기는 <b>지금 상태</b>(온라인 로봇·오늘 감지·검수 대기)이고,
 * 기간 집계는 {@code /stats/*} 가 맡는다.
 */
@RestController
@RequestMapping("/api/v1/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    private final DashboardService dashboardService;

    /**
     * @param tz "오늘" 을 끊는 기준. 기본 {@code Asia/Seoul}.
     *           명세에는 없지만 받는다 — UTC 로 끊으면 한국 시각 오전 9시에 날짜가 바뀌어
     *           "오늘 몇 건" 이 아침마다 틀린다.
     */
    @GetMapping
    public ApiResponse<DashboardResponse> dashboard(
            @AuthenticationPrincipal Long userId,
            @RequestParam Long teamId,
            @RequestParam(required = false) String tz) {
        return ApiResponse.success(dashboardService.getDashboard(teamId, tz, userId));
    }
}
