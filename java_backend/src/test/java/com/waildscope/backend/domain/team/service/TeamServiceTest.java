package com.waildscope.backend.domain.team.service;

import com.waildscope.backend.domain.team.dto.TeamResponse;
import com.waildscope.backend.domain.team.dto.UpdateTeamRequest;
import com.waildscope.backend.domain.team.mapper.TeamMapper;
import com.waildscope.backend.domain.team.mapper.TeamMemberMapper;
import com.waildscope.backend.domain.team.vo.Team;
import com.waildscope.backend.domain.team.vo.TeamRole;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 권한 판정과 "OWNER 는 팀당 1명" 규칙이 이 서비스의 핵심이다.
 * 여기가 틀리면 남의 팀이 보이거나, 주인 없는 팀 / 주인 둘인 팀이 생긴다.
 */
@ExtendWith(MockitoExtension.class)
class TeamServiceTest {

    private static final Long TEAM_ID = 1L;
    private static final Long ACTOR = 10L;      // 요청하는 사람
    private static final Long TARGET = 20L;     // 조작 대상

    @Mock TeamMapper teamMapper;
    @Mock TeamMemberMapper teamMemberMapper;
    @InjectMocks TeamService teamService;

    private void actorIs(TeamRole role) {
        given(teamMemberMapper.findRole(TEAM_ID, ACTOR)).willReturn(Optional.ofNullable(role));
    }

    private void targetIs(TeamRole role) {
        given(teamMemberMapper.findRole(TEAM_ID, TARGET)).willReturn(Optional.ofNullable(role));
    }

    @Nested
    @DisplayName("접근 권한")
    class Access {

        @Test
        @DisplayName("소속이면 팀 내 롤을 돌려준다")
        void member() {
            actorIs(TeamRole.MEMBER);
            assertThat(teamService.requireMember(TEAM_ID, ACTOR)).isEqualTo(TeamRole.MEMBER);
        }

        @Test
        @DisplayName("팀 자체가 없으면 404 — 소속이 아닌 것과 구분한다")
        void teamNotFound() {
            actorIs(null);
            given(teamMapper.findById(TEAM_ID)).willReturn(Optional.empty());

            assertThatThrownBy(() -> teamService.requireMember(TEAM_ID, ACTOR))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.TEAM_NOT_FOUND);
        }

        @Test
        @DisplayName("팀은 있는데 소속이 아니면 403")
        void notMyTeam() {
            actorIs(null);
            given(teamMapper.findById(TEAM_ID)).willReturn(Optional.of(new Team()));

            assertThatThrownBy(() -> teamService.requireMember(TEAM_ID, ACTOR))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN_TEAM);
        }

        @Test
        @DisplayName("MEMBER 는 관리 작업을 못 한다 (REQUIRE_MANAGER)")
        void memberCannotManage() {
            actorIs(TeamRole.MEMBER);

            assertThatThrownBy(() -> teamService.requireManage(TEAM_ID, ACTOR))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.REQUIRE_MANAGER);
        }

        @Test
        @DisplayName("MANAGER 는 관리 작업을 할 수 있다")
        void managerCanManage() {
            actorIs(TeamRole.MANAGER);
            assertThat(teamService.requireManage(TEAM_ID, ACTOR)).isEqualTo(TeamRole.MANAGER);
        }

        @Test
        @DisplayName("MANAGER 라도 OWNER 전용 작업은 막힌다 (REQUIRE_OWNER)")
        void managerIsNotOwner() {
            actorIs(TeamRole.MANAGER);

            assertThatThrownBy(() -> teamService.requireOwner(TEAM_ID, ACTOR))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.REQUIRE_OWNER);
        }
    }

    @Nested
    @DisplayName("소유권 양도 (권한 변경)")
    class TransferOwnership {

        /** OWNER 는 팀당 1명이라, 승격은 곧 양도다. 순서가 틀리면 유니크 제약에 걸린다. */
        @Test
        @DisplayName("OWNER 로 올리면 기존 OWNER 가 MANAGER 로 내려간다 — 강등이 먼저다")
        void promotionDemotesPreviousOwner() {
            actorIs(TeamRole.OWNER);
            targetIs(TeamRole.MEMBER);

            teamService.updateMemberRole(TEAM_ID, TARGET, ACTOR, TeamRole.OWNER);

            InOrder order = Mockito.inOrder(teamMemberMapper);
            order.verify(teamMemberMapper).updateRole(TEAM_ID, ACTOR, TeamRole.MANAGER);
            order.verify(teamMemberMapper).updateRole(TEAM_ID, TARGET, TeamRole.OWNER);
        }

        @Test
        @DisplayName("OWNER 가 자신을 내리려 하면 409 — 받을 사람이 없다")
        void ownerCannotStepDownAlone() {
            actorIs(TeamRole.OWNER);

            assertThatThrownBy(() ->
                    teamService.updateMemberRole(TEAM_ID, ACTOR, ACTOR, TeamRole.MANAGER))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.LAST_OWNER);
            verify(teamMemberMapper, never()).updateRole(anyLong(), anyLong(), any());
        }

        @Test
        @DisplayName("MANAGER 는 권한을 바꿀 수 없다 — 열면 스스로 OWNER 가 된다")
        void managerCannotChangeRoles() {
            actorIs(TeamRole.MANAGER);

            assertThatThrownBy(() ->
                    teamService.updateMemberRole(TEAM_ID, TARGET, ACTOR, TeamRole.OWNER))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.REQUIRE_OWNER);
        }

        @Test
        @DisplayName("MEMBER 를 MANAGER 로 올릴 때는 양도가 아니다")
        void promoteToManagerIsNotTransfer() {
            actorIs(TeamRole.OWNER);
            targetIs(TeamRole.MEMBER);

            teamService.updateMemberRole(TEAM_ID, TARGET, ACTOR, TeamRole.MANAGER);

            verify(teamMemberMapper).updateRole(TEAM_ID, TARGET, TeamRole.MANAGER);
            verify(teamMemberMapper, never()).updateRole(TEAM_ID, ACTOR, TeamRole.MANAGER);
        }

        @Test
        @DisplayName("이미 같은 롤이면 아무것도 하지 않는다")
        void noopWhenSameRole() {
            actorIs(TeamRole.OWNER);
            targetIs(TeamRole.MANAGER);

            teamService.updateMemberRole(TEAM_ID, TARGET, ACTOR, TeamRole.MANAGER);

            verify(teamMemberMapper, never()).updateRole(anyLong(), anyLong(), any());
        }
    }

    @Nested
    @DisplayName("팀원 제거")
    class Remove {

        @Test
        @DisplayName("OWNER 는 제거할 수 없다 — 소유권을 먼저 넘겨야 한다")
        void cannotRemoveOwner() {
            actorIs(TeamRole.OWNER);
            targetIs(TeamRole.OWNER);

            assertThatThrownBy(() -> teamService.removeMember(TEAM_ID, TARGET, ACTOR))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.LAST_OWNER);
            verify(teamMemberMapper, never()).delete(anyLong(), anyLong());
        }

        @Test
        @DisplayName("MANAGER 는 MEMBER 를 내보낼 수 있다")
        void managerRemovesMember() {
            actorIs(TeamRole.MANAGER);
            targetIs(TeamRole.MEMBER);

            teamService.removeMember(TEAM_ID, TARGET, ACTOR);

            verify(teamMemberMapper).delete(TEAM_ID, TARGET);
        }

        @Test
        @DisplayName("MANAGER 끼리는 내보낼 수 없다 — 관리자 축출 방지")
        void managerCannotRemoveManager() {
            actorIs(TeamRole.MANAGER);
            targetIs(TeamRole.MANAGER);

            assertThatThrownBy(() -> teamService.removeMember(TEAM_ID, TARGET, ACTOR))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.REQUIRE_OWNER);
            verify(teamMemberMapper, never()).delete(anyLong(), anyLong());
        }

        @Test
        @DisplayName("OWNER 는 MANAGER 도 내보낼 수 있다")
        void ownerRemovesManager() {
            actorIs(TeamRole.OWNER);
            targetIs(TeamRole.MANAGER);

            teamService.removeMember(TEAM_ID, TARGET, ACTOR);

            verify(teamMemberMapper).delete(TEAM_ID, TARGET);
        }

        @Test
        @DisplayName("팀원이 아닌 사람을 조작하면 404")
        void targetNotMember() {
            actorIs(TeamRole.OWNER);
            targetIs(null);

            assertThatThrownBy(() -> teamService.removeMember(TEAM_ID, TARGET, ACTOR))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.TEAM_NOT_FOUND);
        }
    }

    @Nested
    @DisplayName("팀 나가기")
    class Leave {

        @Test
        @DisplayName("OWNER 는 나갈 수 없다 — 주인 없는 팀이 된다")
        void ownerCannotLeave() {
            actorIs(TeamRole.OWNER);

            assertThatThrownBy(() -> teamService.leave(TEAM_ID, ACTOR))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.LAST_OWNER);
            verify(teamMemberMapper, never()).delete(anyLong(), anyLong());
        }

        @Test
        @DisplayName("MANAGER 는 그냥 나갈 수 있다")
        void managerCanLeave() {
            actorIs(TeamRole.MANAGER);

            teamService.leave(TEAM_ID, ACTOR);

            verify(teamMemberMapper).delete(TEAM_ID, ACTOR);
        }

        @Test
        @DisplayName("MEMBER 는 그냥 나갈 수 있다")
        void memberCanLeave() {
            actorIs(TeamRole.MEMBER);

            teamService.leave(TEAM_ID, ACTOR);

            verify(teamMemberMapper).delete(TEAM_ID, ACTOR);
        }
    }

    /**
     * 혼자 남은 OWNER 의 유일한 출구다. 넘길 상대가 없어 나가지도 못하는데 삭제까지 없으면
     * 그 팀은 영영 목록에 남는다 — 실제로 막혔던 자리다.
     */
    @Nested
    @DisplayName("팀 삭제")
    class Delete {

        @Test
        @DisplayName("★ 혼자 남은 OWNER 가 팀을 지울 수 있다")
        void lastOwnerCanDelete() {
            actorIs(TeamRole.OWNER);
            given(teamMapper.countActiveRobots(TEAM_ID)).willReturn(0);

            teamService.delete(TEAM_ID, ACTOR);

            verify(teamMapper).softDelete(TEAM_ID);
        }

        @Test
        @DisplayName("MANAGER 는 지울 수 없다 — OWNER 전용이다")
        void managerCannotDelete() {
            actorIs(TeamRole.MANAGER);

            assertThatThrownBy(() -> teamService.delete(TEAM_ID, ACTOR))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.REQUIRE_OWNER);
            verify(teamMapper, never()).softDelete(anyLong());
        }

        @Test
        @DisplayName("남의 팀은 지울 수 없다")
        void nonMemberCannotDelete() {
            actorIs(null);

            assertThatThrownBy(() -> teamService.delete(TEAM_ID, ACTOR))
                    .isInstanceOf(BusinessException.class);
            verify(teamMapper, never()).softDelete(anyLong());
        }

        /**
         * ★ 로봇을 조용히 고아로 만들면 안 된다.
         *
         * <p>로봇 접근 권한이 팀 소속으로만 판정되므로, 팀이 사라지면 그 로봇과 감지 이력에
         * <b>아무도 닿을 수 없게 된다.</b> 되돌릴 방법도 없다.
         */
        @Test
        @DisplayName("★ 로봇이 남아 있으면 거부한다 (고아 로봇 방지)")
        void rejectsWhenRobotsRemain() {
            actorIs(TeamRole.OWNER);
            given(teamMapper.countActiveRobots(TEAM_ID)).willReturn(2);

            assertThatThrownBy(() -> teamService.delete(TEAM_ID, ACTOR))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.TEAM_HAS_ROBOTS);
            verify(teamMapper, never()).softDelete(anyLong());
        }
    }

    @Nested
    @DisplayName("팀 수정")
    class Update {

        private final TeamResponse detail =
                new TeamResponse(TEAM_ID, "산악생태연구팀", null, TeamRole.OWNER, 1, 0, null);

        /** UPDATE 문의 SET 이 비면 SQL 이 깨진다. 바꿀 게 없으면 아예 호출하지 않아야 한다. */
        @Test
        @DisplayName("바꿀 필드가 하나도 없으면 UPDATE 를 실행하지 않는다")
        void skipsEmptyPatch() {
            actorIs(TeamRole.OWNER);
            given(teamMapper.findDetail(TEAM_ID, ACTOR)).willReturn(Optional.of(detail));

            teamService.update(TEAM_ID, ACTOR, new UpdateTeamRequest(null, null));

            verify(teamMapper, never()).update(anyLong(), any(), any());
        }

        @Test
        @DisplayName("MANAGER 도 팀 정보를 수정할 수 있다")
        void managerCanUpdate() {
            actorIs(TeamRole.MANAGER);
            given(teamMapper.findDetail(TEAM_ID, ACTOR)).willReturn(Optional.of(detail));

            teamService.update(TEAM_ID, ACTOR, new UpdateTeamRequest(null, "새 소개"));

            verify(teamMapper).update(TEAM_ID, null, "새 소개");
        }
    }
}
