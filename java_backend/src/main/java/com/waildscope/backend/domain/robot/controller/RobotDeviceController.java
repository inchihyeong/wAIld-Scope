package com.waildscope.backend.domain.robot.controller;

import com.waildscope.backend.domain.robot.dto.RobotDeviceResponse;
import com.waildscope.backend.domain.robot.service.RobotDeviceService;
import com.waildscope.backend.global.common.ApiResponse;
import com.waildscope.backend.global.common.ListResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 로봇 장치(라파·젯슨) 조회. 정본은 docs/LIVEKIT_SYNC.md 4.1.
 *
 * <p><b>등록 API 가 없다.</b> 장치가 LiveKit 토큰을 처음 받아 갈 때 행이 생긴다 —
 * 장치별 API 키를 없애면서(2026-07-31) 사람이 미리 등록할 이유도 같이 사라졌다.
 */
@RestController
@RequestMapping("/api/v1/robots/{robotUid}/devices")
@RequiredArgsConstructor
public class RobotDeviceController {

    private final RobotDeviceService robotDeviceService;

    /**
     * 장치 목록 (팀원).
     *
     * <p>화면에서 로봇이 살아 있는지 판단하는 근거가 여기 있다 — {@code lastSeenAt}.
     * 갱신 주기가 1시간이라 <b>"지금 온라인" 이 아니라 "최근 접속" 으로 표현할 것.</b>
     * 목록이 비어 있으면 그 로봇에 장치가 한 번도 접속하지 않은 것이다.
     */
    @GetMapping
    public ApiResponse<ListResponse<RobotDeviceResponse>> list(@AuthenticationPrincipal Long userId,
                                                               @PathVariable String robotUid) {
        return ApiResponse.success(ListResponse.of(robotDeviceService.getDevices(robotUid, userId)));
    }
}
