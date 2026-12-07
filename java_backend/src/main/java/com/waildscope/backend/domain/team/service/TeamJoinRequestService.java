package com.waildscope.backend.domain.team.service;

import com.waildscope.backend.domain.team.dto.JoinCodeResponse;
import com.waildscope.backend.domain.team.dto.JoinRequestCreatedResponse;
import com.waildscope.backend.domain.team.dto.MyJoinRequestResponse;
import com.waildscope.backend.domain.team.dto.TeamJoinRequestResponse;
import com.waildscope.backend.domain.team.mapper.TeamJoinRequestMapper;
import com.waildscope.backend.domain.team.mapper.TeamMapper;
import com.waildscope.backend.domain.team.mapper.TeamMemberMapper;
import com.waildscope.backend.domain.team.vo.JoinRequestStatus;
import com.waildscope.backend.domain.team.vo.Team;
import com.waildscope.backend.domain.team.vo.TeamJoinRequest;
import com.waildscope.backend.domain.team.vo.TeamMember;
import com.waildscope.backend.domain.team.vo.TeamRole;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 초대 코드 기반 가입 신청. 이메일 초대({@link InvitationService})와 방향이 반대다 —
 * <b>신청자가 당겨오고 관리자가 승인</b>한다. 이메일 초대(관리자가 밀어주기)와 공존한다.
 * <p>
 * 상태 규약은 초대와 같다: 행은 지우지 않고 상태만 바꾸며, PENDING 만 generated column 으로 유일성을 건다.
 */
@Service
@RequiredArgsConstructor
public class TeamJoinRequestService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    // 사람이 눈으로 읽고 옮겨 적는 코드라 혼동되는 문자(0/O, 1/I/L)를 뺀다
    private static final char[] CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789".toCharArray();
    private static final int CODE_LENGTH = 8;
    private static final int MAX_CODE_TRIES = 10;

    private final TeamJoinRequestMapper joinRequestMapper;
    private final TeamMapper teamMapper;
    private final TeamMemberMapper teamMemberMapper;
    private final TeamService teamService;

    // ── 초대 코드 ──────────────────────────────────────────────────────

    /**
     * 팀의 현재 초대 코드. 아직 발급 전이면 {@code joinCode} 가 {@code null} 이다.
     *
     * <p>★ <b>팀원 전원이 볼 수 있다</b> (2026-08-05 변경, 전에는 OWNER·MANAGER 전용).
     * 코드를 아는 것만으로는 아무도 팀에 못 들어온다 — <b>가입은 관리자 승인을 거쳐야</b>
     * 하므로 코드 자체는 비밀이 아니라 <b>공유하라고 있는 값</b>이다.
     * 관리자로 묶어 두면 MEMBER 가 팀 설정 화면을 열 때마다 403 을 받는다.
     *
     * <p><b>발급·재발급({@link #regenerateJoinCode})은 관리자 전용으로 남긴다.</b>
     * 그쪽은 이전 코드를 즉시 무효로 만드는 파괴적 동작이라 아무나 누르면 안 된다.
     */
    public JoinCodeResponse getJoinCode(Long teamId, Long userId) {
        teamService.requireMember(teamId, userId);
        return new JoinCodeResponse(teamId, teamMapper.findJoinCode(teamId));
    }

    /**
     * 초대 코드 발급/재발급 (관리자). 재발급하면 이전 코드는 즉시 무효가 된다
     * (덮어쓰기 — 유출된 코드를 끊는 수단이기도 하다).
     */
    @Transactional
    public JoinCodeResponse regenerateJoinCode(Long teamId, Long userId) {
        teamService.requireManage(teamId, userId);
        String code = generateUniqueCode();
        teamMapper.updateJoinCode(teamId, code);
        return new JoinCodeResponse(teamId, code);
    }

    // ── 신청자 ─────────────────────────────────────────────────────────

    /** 초대 코드로 가입 신청. 관리자 승인 전까지 PENDING 으로 남는다. */
    @Transactional
    public JoinRequestCreatedResponse requestJoin(Long userId, String code) {
        Team team = teamMapper.findByJoinCode(code.trim())
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_JOIN_CODE));

        if (teamMemberMapper.findRole(team.getId(), userId).isPresent()) {
            throw new BusinessException(ErrorCode.ALREADY_MEMBER);
        }
        if (joinRequestMapper.existsPending(team.getId(), userId)) {
            throw new BusinessException(ErrorCode.DUPLICATE_JOIN_REQUEST);
        }

        TeamJoinRequest request = TeamJoinRequest.builder()
                .teamId(team.getId())
                .userId(userId)
                .status(JoinRequestStatus.PENDING)
                .build();
        joinRequestMapper.insert(request);

        return new JoinRequestCreatedResponse(
                request.getId(), team.getId(), team.getName(), JoinRequestStatus.PENDING);
    }

    /** 내가 보낸 가입 신청 (대기 중). */
    public List<MyJoinRequestResponse> getMyJoinRequests(Long userId) {
        return joinRequestMapper.findPendingByUserId(userId);
    }

    /**
     * 내 가입 신청 취소.
     * <p>
     * 남의 신청을 id 만 바꿔 취소하지 못하도록 본인 여부를 검증하고, 존재 노출도 막아 모두 같은 404 를 준다.
     */
    @Transactional
    public void cancel(Long requestId, Long userId) {
        TeamJoinRequest request = joinRequestMapper.findById(requestId)
                .orElseThrow(() -> new BusinessException(ErrorCode.JOIN_REQUEST_NOT_FOUND));

        if (!request.getUserId().equals(userId) || request.getStatus() != JoinRequestStatus.PENDING) {
            throw new BusinessException(ErrorCode.JOIN_REQUEST_NOT_FOUND);
        }
        joinRequestMapper.updateStatus(requestId, JoinRequestStatus.CANCELED, userId, LocalDateTime.now());
    }

    // ── 관리자: 신청 처리 ───────────────────────────────────────────────

    /** 팀의 대기 중 가입 신청 목록 (관리자). */
    public List<TeamJoinRequestResponse> getTeamJoinRequests(Long teamId, Long userId) {
        teamService.requireManage(teamId, userId);
        return joinRequestMapper.findPendingByTeamId(teamId);
    }

    /**
     * 가입 신청 승인 (관리자). 부여 롤은 MEMBER 고정 — 승격은 권한 변경(3.8)으로 한다.
     * <p>
     * 멤버 추가와 상태 변경이 한 트랜잭션이어야 한다 — 갈라지면 "승인했는데 팀에 없는" 상태가 된다.
     */
    @Transactional
    public void approve(Long teamId, Long requestId, Long actorId) {
        teamService.requireManage(teamId, actorId);
        TeamJoinRequest request = findPendingInTeam(requestId, teamId);

        // 신청 후 이메일 초대 등 다른 경로로 이미 들어왔을 수 있다. 그러면 중복 INSERT(uk_team_members)만 피하고
        // 신청은 그대로 정리(APPROVED)한다
        boolean alreadyMember = teamMemberMapper.findRole(teamId, request.getUserId()).isPresent();

        if (joinRequestMapper.updateStatus(
                requestId, JoinRequestStatus.APPROVED, actorId, LocalDateTime.now()) == 0) {
            throw new BusinessException(ErrorCode.JOIN_REQUEST_NOT_FOUND);
        }
        if (!alreadyMember) {
            teamMemberMapper.insert(TeamMember.builder()
                    .teamId(teamId)
                    .userId(request.getUserId())
                    .role(TeamRole.MEMBER)
                    .build());
        }
    }

    /** 가입 신청 거절 (관리자). 행은 지우지 않고 상태만 REJECTED 로 바꾼다. */
    @Transactional
    public void reject(Long teamId, Long requestId, Long actorId) {
        teamService.requireManage(teamId, actorId);
        findPendingInTeam(requestId, teamId);

        if (joinRequestMapper.updateStatus(
                requestId, JoinRequestStatus.REJECTED, actorId, LocalDateTime.now()) == 0) {
            throw new BusinessException(ErrorCode.JOIN_REQUEST_NOT_FOUND);
        }
    }

    /**
     * 이 팀의 PENDING 신청만 꺼낸다.
     * 다른 팀의 신청을 id 만 바꿔 처리하지 못하도록 teamId 일치까지 확인하고, 모두 같은 404 로 답한다.
     */
    private TeamJoinRequest findPendingInTeam(Long requestId, Long teamId) {
        TeamJoinRequest request = joinRequestMapper.findById(requestId)
                .orElseThrow(() -> new BusinessException(ErrorCode.JOIN_REQUEST_NOT_FOUND));

        if (!request.getTeamId().equals(teamId) || request.getStatus() != JoinRequestStatus.PENDING) {
            throw new BusinessException(ErrorCode.JOIN_REQUEST_NOT_FOUND);
        }
        return request;
    }

    /** join_code 는 UNIQUE 라 충돌하면 다시 뽑는다. 사실상 첫 시도에 성공한다. */
    private String generateUniqueCode() {
        for (int i = 0; i < MAX_CODE_TRIES; i++) {
            String code = randomCode();
            if (!teamMapper.existsByJoinCode(code)) {
                return code;
            }
        }
        throw new BusinessException(ErrorCode.INTERNAL_ERROR, "초대 코드 생성에 실패했습니다. 다시 시도해 주세요.");
    }

    private String randomCode() {
        StringBuilder sb = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            sb.append(CODE_ALPHABET[SECURE_RANDOM.nextInt(CODE_ALPHABET.length)]);
        }
        return sb.toString();
    }
}
