package com.waildscope.backend.domain.team.controller;

import com.waildscope.backend.domain.team.dto.CreateInvitationRequest;
import com.waildscope.backend.domain.team.dto.CreateTeamRequest;
import com.waildscope.backend.domain.team.dto.InvitationCreatedResponse;
import com.waildscope.backend.domain.team.dto.JoinCodeResponse;
import com.waildscope.backend.domain.team.dto.JoinRequestCreatedResponse;
import com.waildscope.backend.domain.team.dto.JoinTeamRequest;
import com.waildscope.backend.domain.team.dto.MemberRoleResponse;
import com.waildscope.backend.domain.team.dto.TeamInvitationResponse;
import com.waildscope.backend.domain.team.dto.TeamJoinRequestResponse;
import com.waildscope.backend.domain.team.dto.TeamMemberResponse;
import com.waildscope.backend.domain.team.dto.TeamResponse;
import com.waildscope.backend.domain.team.dto.TeamSummaryResponse;
import com.waildscope.backend.domain.team.dto.UpdateMemberRoleRequest;
import com.waildscope.backend.domain.team.dto.UpdateTeamRequest;
import com.waildscope.backend.domain.team.service.InvitationService;
import com.waildscope.backend.domain.team.service.TeamJoinRequestService;
import com.waildscope.backend.domain.team.service.TeamService;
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
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/teams")
@RequiredArgsConstructor
public class TeamController {

    private final TeamService teamService;
    private final InvitationService invitationService;
    private final TeamJoinRequestService teamJoinRequestService;

    /** 내 팀 목록 (2.1) — 로그인 직후 화면 분기의 기준. */
    @GetMapping
    public ApiResponse<ListResponse<TeamSummaryResponse>> myTeams(
            @AuthenticationPrincipal Long userId) {
        return ApiResponse.success(ListResponse.of(teamService.getMyTeams(userId)));
    }

    /** 팀 생성 (3.1) — 생성자가 OWNER 가 된다. */
    @PostMapping
    public ResponseEntity<ApiResponse<TeamResponse>> create(
            @AuthenticationPrincipal Long userId,
            @Valid @RequestBody CreateTeamRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(teamService.create(userId, request)));
    }

    /** 팀 상세 (3.2) */
    @GetMapping("/{teamId}")
    public ApiResponse<TeamResponse> detail(@AuthenticationPrincipal Long userId,
                                            @PathVariable Long teamId) {
        return ApiResponse.success(teamService.getDetail(teamId, userId));
    }

    /** 팀 수정 (3.3, OWNER) */
    @PatchMapping("/{teamId}")
    public ApiResponse<TeamResponse> update(@AuthenticationPrincipal Long userId,
                                            @PathVariable Long teamId,
                                            @Valid @RequestBody UpdateTeamRequest request) {
        return ApiResponse.success(teamService.update(teamId, userId, request));
    }

    /**
     * 팀 삭제 (3.16, <b>OWNER 전용</b>). 소프트 삭제다.
     *
     * <p><b>혼자 남은 OWNER 의 유일한 출구다.</b> OWNER 는 소유권을 넘기기 전엔 못 나가는데
     * ({@code LAST_OWNER}) 혼자면 넘길 상대가 없어, 이 경로가 없으면 팀이 영영 목록에 남는다.
     *
     * <p><b>로봇이 남아 있으면 409 {@code TEAM_HAS_ROBOTS}</b> 다 — 로봇 접근 권한이 팀 소속으로만
     * 판정돼서, 팀을 지우면 그 로봇과 감지 이력에 아무도 닿을 수 없게 된다. 로봇을 먼저 지울 것.
     * 팀원이 여럿인 것은 막지 않는다(다시 초대하면 복구된다).
     */
    @DeleteMapping("/{teamId}")
    public ApiResponse<Void> delete(@AuthenticationPrincipal Long userId,
                                    @PathVariable Long teamId) {
        teamService.delete(teamId, userId);
        return ApiResponse.success(null);
    }

    /** 팀원 목록 (3.4) */
    @GetMapping("/{teamId}/members")
    public ApiResponse<ListResponse<TeamMemberResponse>> members(
            @AuthenticationPrincipal Long userId,
            @PathVariable Long teamId) {
        return ApiResponse.success(ListResponse.of(teamService.getMembers(teamId, userId)));
    }

    /**
     * 팀 나가기 (3.10).
     * `/{userId}` 보다 먼저 선언해 두지만, 스프링은 리터럴 경로를 우선하므로 순서와 무관하게 이쪽이 잡힌다.
     */
    @DeleteMapping("/{teamId}/members/me")
    public ApiResponse<Void> leave(@AuthenticationPrincipal Long userId,
                                   @PathVariable Long teamId) {
        teamService.leave(teamId, userId);
        return ApiResponse.success(null);
    }

    /** 팀원 권한 변경 (3.8, OWNER) */
    @PatchMapping("/{teamId}/members/{targetUserId}")
    public ApiResponse<MemberRoleResponse> updateMemberRole(
            @AuthenticationPrincipal Long userId,
            @PathVariable Long teamId,
            @PathVariable Long targetUserId,
            @Valid @RequestBody UpdateMemberRoleRequest request) {
        return ApiResponse.success(
                teamService.updateMemberRole(teamId, targetUserId, userId, request.role()));
    }

    /** 팀원 제거 (3.9, OWNER) */
    @DeleteMapping("/{teamId}/members/{targetUserId}")
    public ApiResponse<Void> removeMember(@AuthenticationPrincipal Long userId,
                                          @PathVariable Long teamId,
                                          @PathVariable Long targetUserId) {
        teamService.removeMember(teamId, targetUserId, userId);
        return ApiResponse.success(null);
    }

    /** 대기 중인 초대 목록 (3.5, OWNER) */
    @GetMapping("/{teamId}/invitations")
    public ApiResponse<ListResponse<TeamInvitationResponse>> teamInvitations(
            @AuthenticationPrincipal Long userId,
            @PathVariable Long teamId) {
        return ApiResponse.success(
                ListResponse.of(invitationService.getTeamInvitations(teamId, userId)));
    }

    /** 팀원 초대 (3.6, OWNER) */
    @PostMapping("/{teamId}/invitations")
    public ResponseEntity<ApiResponse<InvitationCreatedResponse>> invite(
            @AuthenticationPrincipal Long userId,
            @PathVariable Long teamId,
            @Valid @RequestBody CreateInvitationRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(invitationService.create(teamId, userId, request)));
    }

    /**
     * 초대 코드 조회 — <b>팀원 전원</b> (2026-08-05, 전에는 OWNER·MANAGER 전용).
     *
     * <p>코드를 아는 것만으로는 아무도 팀에 못 들어온다 — 가입은 관리자 승인을 거친다.
     * 즉 이 값은 비밀이 아니라 <b>공유하라고 있는 것</b>이라, MEMBER 가 팀 화면을 열 때마다
     * 403 을 받을 이유가 없다. <b>발급·재발급만 관리자 전용</b>으로 남긴다.
     *
     * <p>아직 발급 전이면 {@code joinCode} 가 {@code null} 이다.
     */
    @GetMapping("/{teamId}/join-code")
    public ApiResponse<JoinCodeResponse> joinCode(@AuthenticationPrincipal Long userId,
                                                  @PathVariable Long teamId) {
        return ApiResponse.success(teamJoinRequestService.getJoinCode(teamId, userId));
    }

    /** 초대 코드 발급/재발급 (관리자) — 재발급하면 이전 코드는 무효가 된다. */
    @PostMapping("/{teamId}/join-code")
    public ApiResponse<JoinCodeResponse> regenerateJoinCode(@AuthenticationPrincipal Long userId,
                                                            @PathVariable Long teamId) {
        return ApiResponse.success(teamJoinRequestService.regenerateJoinCode(teamId, userId));
    }

    /** 초대 코드로 가입 신청 — 관리자 승인 대기 상태로 생성된다. */
    @PostMapping("/join")
    public ResponseEntity<ApiResponse<JoinRequestCreatedResponse>> join(
            @AuthenticationPrincipal Long userId,
            @Valid @RequestBody JoinTeamRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(teamJoinRequestService.requestJoin(userId, request.code())));
    }

    /** 대기 중인 가입 신청 목록 (관리자) */
    @GetMapping("/{teamId}/join-requests")
    public ApiResponse<ListResponse<TeamJoinRequestResponse>> joinRequests(
            @AuthenticationPrincipal Long userId,
            @PathVariable Long teamId) {
        return ApiResponse.success(
                ListResponse.of(teamJoinRequestService.getTeamJoinRequests(teamId, userId)));
    }

    /** 가입 신청 승인 (관리자) — 승인 시 MEMBER 로 합류. */
    @PostMapping("/{teamId}/join-requests/{requestId}/approve")
    public ApiResponse<Void> approveJoinRequest(@AuthenticationPrincipal Long userId,
                                                @PathVariable Long teamId,
                                                @PathVariable Long requestId) {
        teamJoinRequestService.approve(teamId, requestId, userId);
        return ApiResponse.success(null);
    }

    /** 가입 신청 거절 (관리자) */
    @PostMapping("/{teamId}/join-requests/{requestId}/reject")
    public ApiResponse<Void> rejectJoinRequest(@AuthenticationPrincipal Long userId,
                                               @PathVariable Long teamId,
                                               @PathVariable Long requestId) {
        teamJoinRequestService.reject(teamId, requestId, userId);
        return ApiResponse.success(null);
    }
}
