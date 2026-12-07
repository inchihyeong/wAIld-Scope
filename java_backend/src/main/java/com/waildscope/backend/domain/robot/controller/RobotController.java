package com.waildscope.backend.domain.robot.controller;

import com.waildscope.backend.domain.robot.dto.CreateRobotRequest;
import com.waildscope.backend.domain.robot.dto.ForceReleaseResponse;
import com.waildscope.backend.domain.robot.dto.RobotCreatedResponse;
import com.waildscope.backend.domain.robot.dto.RobotDetailResponse;
import com.waildscope.backend.domain.robot.dto.RobotSummaryResponse;
import com.waildscope.backend.domain.robot.dto.UpdateRobotRequest;
import com.waildscope.backend.domain.robot.service.RobotService;
import com.waildscope.backend.global.common.ApiResponse;
import com.waildscope.backend.global.common.ListResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/robots")
@RequiredArgsConstructor
public class RobotController {

    private final RobotService robotService;

    /** 로봇 목록 (4.1) — 대시보드 핵심. occupiedBy 로 조종 버튼을 분기한다. */
    @GetMapping
    public ApiResponse<ListResponse<RobotSummaryResponse>> list(
            @AuthenticationPrincipal Long userId,
            @RequestParam Long teamId) {
        return ApiResponse.success(ListResponse.of(robotService.getRobots(teamId, userId)));
    }

    /** 로봇 상세 (4.2) */
    @GetMapping("/{robotUid}")
    public ApiResponse<RobotDetailResponse> detail(@AuthenticationPrincipal Long userId,
                                                   @PathVariable String robotUid) {
        return ApiResponse.success(robotService.getDetail(robotUid, userId));
    }

    /** 로봇 등록 (4.3, OWNER·MANAGER) — robotUid 는 서버가 생성한다. */
    @PostMapping
    public ResponseEntity<ApiResponse<RobotCreatedResponse>> create(
            @AuthenticationPrincipal Long userId,
            @Valid @RequestBody CreateRobotRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(robotService.create(request, userId)));
    }

    /** 로봇 수정 (4.4, OWNER·MANAGER) — 표시명 · 엣지 장치 ID. */
    @PatchMapping("/{robotUid}")
    public ApiResponse<RobotDetailResponse> update(@AuthenticationPrincipal Long userId,
                                                   @PathVariable String robotUid,
                                                   @Valid @RequestBody UpdateRobotRequest request) {
        return ApiResponse.success(
                robotService.update(robotUid, request.name(), request.deviceId(), userId));
    }

    /** 로봇 삭제 (4.5, OWNER·MANAGER) — 소프트 삭제. 조종 중이면 409. */
    @DeleteMapping("/{robotUid}")
    public ApiResponse<Void> delete(@AuthenticationPrincipal Long userId,
                                    @PathVariable String robotUid) {
        robotService.delete(robotUid, userId);
        return ApiResponse.success(null);
    }

    /** 조종 강제 회수 (7.4, OWNER 전용) — 세션이 꼬였을 때의 비상구. 멱등하다. */
    @PostMapping("/{robotUid}/control/force-release")
    public ApiResponse<ForceReleaseResponse> forceRelease(@AuthenticationPrincipal Long userId,
                                                          @PathVariable String robotUid) {
        return ApiResponse.success(robotService.forceRelease(robotUid, userId));
    }
}
