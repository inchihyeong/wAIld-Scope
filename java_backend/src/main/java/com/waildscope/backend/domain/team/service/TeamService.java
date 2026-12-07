package com.waildscope.backend.domain.team.service;

import com.waildscope.backend.domain.team.dto.CreateTeamRequest;
import com.waildscope.backend.domain.team.dto.MemberRoleResponse;
import com.waildscope.backend.domain.team.dto.TeamMemberResponse;
import com.waildscope.backend.domain.team.dto.TeamResponse;
import com.waildscope.backend.domain.team.dto.TeamSummaryResponse;
import com.waildscope.backend.domain.team.dto.UpdateTeamRequest;
import com.waildscope.backend.domain.team.mapper.TeamMapper;
import com.waildscope.backend.domain.team.mapper.TeamMemberMapper;
import com.waildscope.backend.domain.team.vo.Team;
import com.waildscope.backend.domain.team.vo.TeamMember;
import com.waildscope.backend.domain.team.vo.TeamRole;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class TeamService {

    private final TeamMapper teamMapper;
    private final TeamMemberMapper teamMemberMapper;

    public List<TeamSummaryResponse> getMyTeams(Long userId) {
        return teamMapper.findSummariesByUserId(userId);
    }

    /** 생성자는 자동으로 OWNER 가 된다. 팀만 만들고 멤버십을 빠뜨리면 본인도 못 들어가므로 한 트랜잭션이다. */
    @Transactional
    public TeamResponse create(Long userId, CreateTeamRequest request) {
        Team team = Team.builder()
                .name(request.name())
                .description(request.description())
                .createdBy(userId)
                .build();
        teamMapper.insert(team);

        teamMemberMapper.insert(TeamMember.builder()
                .teamId(team.getId())
                .userId(userId)
                .role(TeamRole.OWNER)
                .build());

        // created_at·카운트는 DB 가 채우므로 다시 읽어서 응답한다
        return getDetail(team.getId(), userId);
    }

    public TeamResponse getDetail(Long teamId, Long userId) {
        requireMember(teamId, userId);
        return teamMapper.findDetail(teamId, userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TEAM_NOT_FOUND));
    }

    @Transactional
    public TeamResponse update(Long teamId, Long userId, UpdateTeamRequest request) {
        requireManage(teamId, userId);
        // 둘 다 없으면 UPDATE 문의 SET 이 비어 SQL 이 깨진다. 바꿀 게 없으니 그냥 현재 값을 준다
        if (request.name() != null || request.description() != null) {
            teamMapper.update(teamId, request.name(), request.description());
        }
        return getDetail(teamId, userId);
    }

    public List<TeamMemberResponse> getMembers(Long teamId, Long userId) {
        requireMember(teamId, userId);
        return teamMemberMapper.findByTeamId(teamId, userId);
    }

    /**
     * 팀원 권한 변경 (3.8). <b>OWNER 전용</b> — MANAGER 에게 열면 스스로 OWNER 가 될 수 있다.
     * <p>
     * OWNER 는 팀당 1명이므로 <b>누군가를 OWNER 로 올리는 것은 곧 소유권 양도</b>다.
     * 요청자(기존 OWNER)는 MANAGER 로 자동 강등된다.
     */
    @Transactional
    public MemberRoleResponse updateMemberRole(Long teamId, Long targetUserId,
                                               Long actorUserId, TeamRole newRole) {
        requireOwner(teamId, actorUserId);
        TeamRole currentRole = requireTargetMember(teamId, targetUserId);

        if (currentRole == newRole) {
            return new MemberRoleResponse(targetUserId, newRole);
        }
        if (currentRole == TeamRole.OWNER) {
            // 대상이 OWNER = 요청자 자신(1명뿐). 받을 사람 없이 내려올 수는 없다
            throw new BusinessException(ErrorCode.LAST_OWNER);
        }
        if (newRole == TeamRole.OWNER) {
            // 순서가 중요하다 — uk_team_owner 유니크 제약 때문에 자리를 먼저 비워야 한다
            teamMemberMapper.updateRole(teamId, actorUserId, TeamRole.MANAGER);
        }
        teamMemberMapper.updateRole(teamId, targetUserId, newRole);
        return new MemberRoleResponse(targetUserId, newRole);
    }

    /** 팀원 제거 (3.9). MANAGER 는 MEMBER 만 내보낼 수 있다. */
    @Transactional
    public void removeMember(Long teamId, Long targetUserId, Long actorUserId) {
        TeamRole actorRole = requireManage(teamId, actorUserId);
        TeamRole targetRole = requireTargetMember(teamId, targetUserId);

        if (targetRole == TeamRole.OWNER) {
            throw new BusinessException(ErrorCode.LAST_OWNER);
        }
        if (actorRole == TeamRole.MANAGER && targetRole != TeamRole.MEMBER) {
            // 동료 MANAGER 를 서로 내보낼 수 있으면 관리자끼리 축출이 가능해진다
            throw new BusinessException(ErrorCode.REQUIRE_OWNER);
        }
        teamMemberMapper.delete(teamId, targetUserId);
    }

    /**
     * 팀 나가기 (3.10). OWNER 는 소유권을 넘긴 뒤에만 나갈 수 있다 — 주인 없는 팀을 막는다.
     *
     * <p>혼자 남은 OWNER 는 넘길 상대가 없어 <b>영영 못 나간다</b>. 그 출구가 {@link #delete} 다.
     */
    @Transactional
    public void leave(Long teamId, Long userId) {
        if (requireMember(teamId, userId) == TeamRole.OWNER) {
            throw new BusinessException(ErrorCode.LAST_OWNER);
        }
        teamMemberMapper.delete(teamId, userId);
    }

    /**
     * 팀 삭제 (3.16). <b>OWNER 전용</b> — 소프트 삭제다.
     *
     * <h2>왜 필요했나</h2>
     * OWNER 는 소유권을 넘기기 전엔 못 나가는데({@code LAST_OWNER}), <b>혼자 남으면 넘길 상대가
     * 없다.</b> 삭제 경로가 없으면 그 팀은 영영 목록에 남는다 — 실제로 막힌 자리였다.
     *
     * <h2>로봇이 있으면 거부한다</h2>
     * 로봇 접근 권한은 <b>팀 소속으로만</b> 판정된다({@code RobotAccessValidator}).
     * 팀을 지우면 그 로봇에 닿을 경로가 사라져 <b>로봇도 그 감지 이력도 아무도 못 보는 채로</b>
     * 남는다. 조용히 고아로 만드는 대신 로봇을 먼저 정리하게 한다.
     *
     * <p>⚠️ 반대로 <b>팀원이 여럿이어도 막지 않는다.</b> OWNER 가 최종 책임자이고,
     * 팀원은 다시 초대하면 복구되는 관계다 — 로봇처럼 되돌리기 어려운 것과 다르다.
     *
     * <h2>행을 지우지 않는다</h2>
     * {@code detections.team_id} 가 팀을 참조하고 그 데이터는 관측 사실이라 남아야 한다.
     * 소프트 삭제라 <b>{@code team_members} 행도 그대로 남는데</b>, 그것만으로는 접근이
     * 안 끊긴다 — {@code TeamMemberMapper.findRole} 이 {@code teams} 를 조인해
     * 삭제된 팀을 거르는 것이 실제 차단 지점이다. 둘 중 하나만 있으면 <b>목록에서만 사라지고
     * 팀 API 는 전부 그대로 동작한다.</b>
     */
    @Transactional
    public void delete(Long teamId, Long userId) {
        requireOwner(teamId, userId);

        int robotCount = teamMapper.countActiveRobots(teamId);
        if (robotCount > 0) {
            throw new BusinessException(ErrorCode.TEAM_HAS_ROBOTS,
                    "로봇 " + robotCount + "대가 남아 있어 팀을 삭제할 수 없습니다. 로봇을 먼저 삭제하세요.");
        }

        teamMapper.softDelete(teamId);
    }

    /**
     * 팀 소속 확인 — 팀 관련 모든 요청의 관문. 소속이면 팀 내 롤을 준다.
     * <p>
     * 팀 자체가 없으면 404, 있는데 소속이 아니면 403 으로 구분한다.
     */
    public TeamRole requireMember(Long teamId, Long userId) {
        Optional<TeamRole> role = teamMemberMapper.findRole(teamId, userId);
        if (role.isPresent()) {
            return role.get();
        }
        if (teamMapper.findById(teamId).isEmpty()) {
            throw new BusinessException(ErrorCode.TEAM_NOT_FOUND);
        }
        throw new BusinessException(ErrorCode.FORBIDDEN_TEAM);
    }

    /** 팀 운영 권한(OWNER 또는 MANAGER) — 초대, 팀 수정, 팀원 제거. */
    public TeamRole requireManage(Long teamId, Long userId) {
        TeamRole role = requireMember(teamId, userId);
        if (!role.canManage()) {
            throw new BusinessException(ErrorCode.REQUIRE_MANAGER);
        }
        return role;
    }

    public void requireOwner(Long teamId, Long userId) {
        if (requireMember(teamId, userId) != TeamRole.OWNER) {
            throw new BusinessException(ErrorCode.REQUIRE_OWNER);
        }
    }

    /** 조작 대상이 이 팀의 멤버인지. 명세에 전용 코드가 없어 404 로 알린다. */
    private TeamRole requireTargetMember(Long teamId, Long targetUserId) {
        return teamMemberMapper.findRole(teamId, targetUserId)
                .orElseThrow(() -> new BusinessException(
                        ErrorCode.TEAM_NOT_FOUND, "해당 팀원을 찾을 수 없습니다."));
    }
}
