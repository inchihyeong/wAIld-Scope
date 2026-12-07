package com.waildscope.backend.domain.team.controller;

import com.waildscope.backend.domain.team.dto.MyJoinRequestResponse;
import com.waildscope.backend.domain.team.service.TeamJoinRequestService;
import com.waildscope.backend.global.common.ApiResponse;
import com.waildscope.backend.global.common.ListResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 신청자 기준의 가입 신청 API. 팀 기준(코드 발급·목록·승인/거절)은 {@link TeamController} 에 있다
 * (경로가 `/teams/{teamId}/...` 라 그쪽이 자연스럽다). {@link InvitationController} 와 같은 분리 방식이다.
 */
@RestController
@RequestMapping("/api/v1/join-requests")
@RequiredArgsConstructor
public class JoinRequestController {

    private final TeamJoinRequestService teamJoinRequestService;

    /** 내가 보낸 가입 신청 (대기 중) */
    @GetMapping
    public ApiResponse<ListResponse<MyJoinRequestResponse>> myJoinRequests(
            @AuthenticationPrincipal Long userId) {
        return ApiResponse.success(ListResponse.of(teamJoinRequestService.getMyJoinRequests(userId)));
    }

    /** 가입 신청 취소 (본인) */
    @DeleteMapping("/{requestId}")
    public ApiResponse<Void> cancel(@AuthenticationPrincipal Long userId,
                                    @PathVariable Long requestId) {
        teamJoinRequestService.cancel(requestId, userId);
        return ApiResponse.success(null);
    }
}
