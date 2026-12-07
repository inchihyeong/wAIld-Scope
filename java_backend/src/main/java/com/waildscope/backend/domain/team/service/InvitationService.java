package com.waildscope.backend.domain.team.service;

import com.waildscope.backend.domain.team.dto.AcceptInvitationResponse;
import com.waildscope.backend.domain.team.dto.CreateInvitationRequest;
import com.waildscope.backend.domain.team.dto.InvitationCreatedResponse;
import com.waildscope.backend.domain.team.dto.MyInvitationResponse;
import com.waildscope.backend.domain.team.dto.TeamInvitationResponse;
import com.waildscope.backend.domain.team.mapper.InvitationMapper;
import com.waildscope.backend.domain.team.mapper.TeamMapper;
import com.waildscope.backend.domain.team.mapper.TeamMemberMapper;
import com.waildscope.backend.domain.team.vo.Invitation;
import com.waildscope.backend.domain.team.vo.InvitationStatus;
import com.waildscope.backend.domain.team.vo.Team;
import com.waildscope.backend.domain.team.vo.TeamMember;
import com.waildscope.backend.domain.team.vo.TeamRole;
import com.waildscope.backend.domain.user.service.UserService;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;

@Service
@RequiredArgsConstructor
public class InvitationService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int VALID_DAYS = 7;

    private final InvitationMapper invitationMapper;
    private final TeamMapper teamMapper;
    private final TeamMemberMapper teamMemberMapper;
    private final TeamService teamService;
    private final UserService userService;

    /** 내가 받은 초대 (2.2). 로그인한 사용자의 이메일과 일치하는 PENDING 만. */
    public List<MyInvitationResponse> getMyInvitations(Long userId) {
        return invitationMapper.findPendingByEmail(emailOf(userId));
    }

    /**
     * 초대 수락 (2.3).
     * 멤버 추가와 상태 변경이 한 트랜잭션이어야 한다 — 갈라지면 "수락했는데 팀에 없는" 상태가 된다.
     */
    @Transactional
    public AcceptInvitationResponse accept(Long invitationId, Long userId) {
        Invitation invitation = findMyPendingInvitation(invitationId, userId);

        if (invitation.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new BusinessException(ErrorCode.INVITATION_EXPIRED);
        }
        if (teamMemberMapper.findRole(invitation.getTeamId(), userId).isPresent()) {
            throw new BusinessException(ErrorCode.ALREADY_MEMBER);
        }
        Team team = teamMapper.findById(invitation.getTeamId())
                .orElseThrow(() -> new BusinessException(ErrorCode.TEAM_NOT_FOUND));

        teamMemberMapper.insert(TeamMember.builder()
                .teamId(team.getId())
                .userId(userId)
                .role(invitation.getRole())
                .build());
        invitationMapper.updateStatus(invitation.getId(), InvitationStatus.ACCEPTED, LocalDateTime.now());

        return new AcceptInvitationResponse(team.getId(), team.getName(), invitation.getRole());
    }

    /** 초대 거절 (2.4). 행은 지우지 않고 상태만 바꾼다(이력 보존). */
    @Transactional
    public void decline(Long invitationId, Long userId) {
        Invitation invitation = findMyPendingInvitation(invitationId, userId);
        invitationMapper.updateStatus(invitation.getId(), InvitationStatus.DECLINED, LocalDateTime.now());
    }

    public List<TeamInvitationResponse> getTeamInvitations(Long teamId, Long userId) {
        teamService.requireManage(teamId, userId);
        return invitationMapper.findPendingByTeamId(teamId);
    }

    /** 팀원 초대 (3.6). 가입 여부와 무관하게 이메일로 초대한다. */
    @Transactional
    public InvitationCreatedResponse create(Long teamId, Long inviterId, CreateInvitationRequest request) {
        teamService.requireManage(teamId, inviterId);

        // OWNER 는 팀당 1명이라 초대로 만들 수 없다. 허용하면 수락 시점에
        // uk_team_owner 유니크 제약에 걸려 500 이 난다. 소유권은 양도(3.8)로만 넘어간다
        if (request.role() == TeamRole.OWNER) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "OWNER 로는 초대할 수 없습니다. 소유권은 팀원에게 양도해야 합니다.");
        }

        // 대소문자가 다르면 초대가 영영 안 보이므로 저장·조회 모두 소문자로 맞춘다
        String email = request.email().trim().toLowerCase();

        if (teamMemberMapper.existsMemberByEmail(teamId, email)) {
            throw new BusinessException(ErrorCode.ALREADY_MEMBER);
        }
        if (invitationMapper.existsPending(teamId, email)) {
            throw new BusinessException(ErrorCode.DUPLICATE_INVITATION);
        }

        Invitation invitation = Invitation.builder()
                .teamId(teamId)
                .email(email)
                .role(request.role())
                .invitedBy(inviterId)
                .status(InvitationStatus.PENDING)
                .token(generateToken())
                .expiresAt(LocalDateTime.now().plusDays(VALID_DAYS))
                .build();
        invitationMapper.insert(invitation);

        return new InvitationCreatedResponse(
                invitation.getId(), email, invitation.getRole(), invitation.getExpiresAt());
    }

    /** 초대 취소 (3.7, OWNER). */
    @Transactional
    public void cancel(Long invitationId, Long userId) {
        Invitation invitation = invitationMapper.findById(invitationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INVITATION_NOT_FOUND));
        teamService.requireManage(invitation.getTeamId(), userId);

        // 이미 수락/거절된 초대는 취소할 게 없다 (updateStatus 는 PENDING 만 건드린다)
        if (invitationMapper.updateStatus(invitationId, InvitationStatus.CANCELED, LocalDateTime.now()) == 0) {
            throw new BusinessException(ErrorCode.INVITATION_NOT_FOUND);
        }
    }

    /**
     * 내 앞으로 온 PENDING 초대만 꺼낸다.
     * <p>
     * <b>남의 초대를 id 만 바꿔 수락하는 것을 막는 검증이다.</b>
     * 남의 초대인지 이미 처리된 초대인지 알려주면 그 자체가 정보 노출이라 전부 같은 404 로 답한다.
     */
    private Invitation findMyPendingInvitation(Long invitationId, Long userId) {
        Invitation invitation = invitationMapper.findById(invitationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INVITATION_NOT_FOUND));

        if (!invitation.getEmail().equalsIgnoreCase(emailOf(userId))
                || invitation.getStatus() != InvitationStatus.PENDING) {
            throw new BusinessException(ErrorCode.INVITATION_NOT_FOUND);
        }
        return invitation;
    }

    private String emailOf(Long userId) {
        return userService.getById(userId).getEmail();
    }

    /** 초대 링크용 토큰. 지금은 발송 수단이 없어 저장만 한다 (team_invitations.token 은 NOT NULL). */
    private String generateToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
