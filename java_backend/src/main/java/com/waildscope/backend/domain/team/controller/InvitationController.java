package com.waildscope.backend.domain.team.controller;

import com.waildscope.backend.domain.team.dto.AcceptInvitationResponse;
import com.waildscope.backend.domain.team.dto.MyInvitationResponse;
import com.waildscope.backend.domain.team.service.InvitationService;
import com.waildscope.backend.global.common.ApiResponse;
import com.waildscope.backend.global.common.ListResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 받은 사람 기준의 초대 API. 팀 기준(목록·생성)은 {@link TeamController} 에 있다
 * (경로가 `/teams/{teamId}/invitations` 라 그쪽이 자연스럽다).
 */
@RestController
@RequestMapping("/api/v1/invitations")
@RequiredArgsConstructor
public class InvitationController {

    private final InvitationService invitationService;

    /** 내가 받은 초대 (2.2) */
    @GetMapping
    public ApiResponse<ListResponse<MyInvitationResponse>> myInvitations(
            @AuthenticationPrincipal Long userId) {
        return ApiResponse.success(ListResponse.of(invitationService.getMyInvitations(userId)));
    }

    /** 초대 수락 (2.3) */
    @PostMapping("/{invitationId}/accept")
    public ApiResponse<AcceptInvitationResponse> accept(@AuthenticationPrincipal Long userId,
                                                        @PathVariable Long invitationId) {
        return ApiResponse.success(invitationService.accept(invitationId, userId));
    }

    /** 초대 거절 (2.4) */
    @PostMapping("/{invitationId}/decline")
    public ApiResponse<Void> decline(@AuthenticationPrincipal Long userId,
                                     @PathVariable Long invitationId) {
        invitationService.decline(invitationId, userId);
        return ApiResponse.success(null);
    }

    /** 초대 취소 (3.7, OWNER) */
    @DeleteMapping("/{invitationId}")
    public ApiResponse<Void> cancel(@AuthenticationPrincipal Long userId,
                                    @PathVariable Long invitationId) {
        invitationService.cancel(invitationId, userId);
        return ApiResponse.success(null);
    }
}
