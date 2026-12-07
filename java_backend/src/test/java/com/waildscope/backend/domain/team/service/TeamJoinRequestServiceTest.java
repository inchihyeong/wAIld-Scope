package com.waildscope.backend.domain.team.service;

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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 가입 신청은 "남의 신청을 id 만 바꿔 처리할 수 있는가"와 "승인이 곧 팀 합류"라 잘못되면 사고다.
 * 코드 검증·중복·이미 멤버 경로도 여기서 갈린다.
 */
@ExtendWith(MockitoExtension.class)
class TeamJoinRequestServiceTest {

    private static final Long TEAM_ID = 1L;
    private static final Long OTHER_TEAM_ID = 2L;
    private static final Long USER_ID = 10L;      // 신청자
    private static final Long MANAGER_ID = 20L;   // 처리하는 관리자
    private static final Long REQ_ID = 7L;
    private static final String CODE = "ABCD2345";

    @Mock TeamJoinRequestMapper joinRequestMapper;
    @Mock TeamMapper teamMapper;
    @Mock TeamMemberMapper teamMemberMapper;
    @Mock TeamService teamService;
    @InjectMocks TeamJoinRequestService service;

    private TeamJoinRequest request(Long teamId, Long userId, JoinRequestStatus status) {
        return TeamJoinRequest.builder()
                .id(REQ_ID).teamId(teamId).userId(userId).status(status)
                .build();
    }

    @Nested
    @DisplayName("가입 신청")
    class RequestJoin {

        @Test
        @DisplayName("정상 신청 — PENDING 으로 저장된다")
        void ok() {
            given(teamMapper.findByJoinCode(CODE))
                    .willReturn(Optional.of(Team.builder().id(TEAM_ID).name("산악생태연구팀").build()));
            given(teamMemberMapper.findRole(TEAM_ID, USER_ID)).willReturn(Optional.empty());
            given(joinRequestMapper.existsPending(TEAM_ID, USER_ID)).willReturn(false);

            var result = service.requestJoin(USER_ID, CODE);

            assertThat(result.teamId()).isEqualTo(TEAM_ID);
            assertThat(result.status()).isEqualTo(JoinRequestStatus.PENDING);

            ArgumentCaptor<TeamJoinRequest> captor = ArgumentCaptor.forClass(TeamJoinRequest.class);
            verify(joinRequestMapper).insert(captor.capture());
            assertThat(captor.getValue().getStatus()).isEqualTo(JoinRequestStatus.PENDING);
        }

        @Test
        @DisplayName("코드가 팀과 매칭되지 않으면 404 INVALID_JOIN_CODE")
        void invalidCode() {
            given(teamMapper.findByJoinCode(CODE)).willReturn(Optional.empty());

            assertThatThrownBy(() -> service.requestJoin(USER_ID, CODE))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.INVALID_JOIN_CODE);
            verify(joinRequestMapper, never()).insert(any());
        }

        @Test
        @DisplayName("이미 팀원이면 409 ALREADY_MEMBER")
        void alreadyMember() {
            given(teamMapper.findByJoinCode(CODE))
                    .willReturn(Optional.of(Team.builder().id(TEAM_ID).name("t").build()));
            given(teamMemberMapper.findRole(TEAM_ID, USER_ID)).willReturn(Optional.of(TeamRole.MEMBER));

            assertThatThrownBy(() -> service.requestJoin(USER_ID, CODE))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ALREADY_MEMBER);
            verify(joinRequestMapper, never()).insert(any());
        }

        @Test
        @DisplayName("대기 중인 신청이 있으면 409 DUPLICATE_JOIN_REQUEST")
        void duplicate() {
            given(teamMapper.findByJoinCode(CODE))
                    .willReturn(Optional.of(Team.builder().id(TEAM_ID).name("t").build()));
            given(teamMemberMapper.findRole(TEAM_ID, USER_ID)).willReturn(Optional.empty());
            given(joinRequestMapper.existsPending(TEAM_ID, USER_ID)).willReturn(true);

            assertThatThrownBy(() -> service.requestJoin(USER_ID, CODE))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.DUPLICATE_JOIN_REQUEST);
            verify(joinRequestMapper, never()).insert(any());
        }
    }

    @Nested
    @DisplayName("취소")
    class Cancel {

        /** 이게 뚫리면 requestId 만 바꿔가며 남의 신청을 취소할 수 있다. */
        @Test
        @DisplayName("남의 신청은 취소할 수 없다 — 존재를 알리지 않으려고 404 를 준다")
        void cannotCancelSomeoneElses() {
            given(joinRequestMapper.findById(REQ_ID))
                    .willReturn(Optional.of(request(TEAM_ID, 999L, JoinRequestStatus.PENDING)));

            assertThatThrownBy(() -> service.cancel(REQ_ID, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.JOIN_REQUEST_NOT_FOUND);
            verify(joinRequestMapper, never()).updateStatus(any(), any(), any(), any());
        }

        @Test
        @DisplayName("이미 처리된 신청도 404 — 되살아나면 안 된다")
        void alreadyHandled() {
            given(joinRequestMapper.findById(REQ_ID))
                    .willReturn(Optional.of(request(TEAM_ID, USER_ID, JoinRequestStatus.APPROVED)));

            assertThatThrownBy(() -> service.cancel(REQ_ID, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.JOIN_REQUEST_NOT_FOUND);
        }
    }

    @Nested
    @DisplayName("승인")
    class Approve {

        @Test
        @DisplayName("정상 승인 — MEMBER 로 합류하고 상태가 APPROVED 로 바뀐다")
        void ok() {
            given(joinRequestMapper.findById(REQ_ID))
                    .willReturn(Optional.of(request(TEAM_ID, USER_ID, JoinRequestStatus.PENDING)));
            given(teamMemberMapper.findRole(TEAM_ID, USER_ID)).willReturn(Optional.empty());
            given(joinRequestMapper.updateStatus(any(), any(), any(), any())).willReturn(1);

            service.approve(TEAM_ID, REQ_ID, MANAGER_ID);

            ArgumentCaptor<TeamMember> captor = ArgumentCaptor.forClass(TeamMember.class);
            verify(teamMemberMapper).insert(captor.capture());
            assertThat(captor.getValue().getRole()).isEqualTo(TeamRole.MEMBER);
            assertThat(captor.getValue().getUserId()).isEqualTo(USER_ID);
        }

        /** 이게 뚫리면 다른 팀 관리자가 requestId 만 바꿔 남의 팀 신청을 승인해 자기 팀에 넣을 수 있다. */
        @Test
        @DisplayName("다른 팀의 신청은 이 팀 관리자가 승인할 수 없다 — 404")
        void cannotApproveOtherTeamsRequest() {
            given(joinRequestMapper.findById(REQ_ID))
                    .willReturn(Optional.of(request(OTHER_TEAM_ID, USER_ID, JoinRequestStatus.PENDING)));

            assertThatThrownBy(() -> service.approve(TEAM_ID, REQ_ID, MANAGER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.JOIN_REQUEST_NOT_FOUND);
            verify(teamMemberMapper, never()).insert(any());
        }

        @Test
        @DisplayName("이미 팀원이면(다른 경로로 합류) 중복 INSERT 없이 신청만 정리한다")
        void alreadyMemberSkipsInsert() {
            given(joinRequestMapper.findById(REQ_ID))
                    .willReturn(Optional.of(request(TEAM_ID, USER_ID, JoinRequestStatus.PENDING)));
            given(teamMemberMapper.findRole(TEAM_ID, USER_ID)).willReturn(Optional.of(TeamRole.MEMBER));
            given(joinRequestMapper.updateStatus(any(), any(), any(), any())).willReturn(1);

            service.approve(TEAM_ID, REQ_ID, MANAGER_ID);

            verify(teamMemberMapper, never()).insert(any());
        }
    }

    @Nested
    @DisplayName("초대 코드 발급")
    class Regenerate {

        @Test
        @DisplayName("코드가 충돌하면 다시 뽑아 유일한 값을 저장한다")
        void retriesOnCollision() {
            // 첫 시도는 이미 존재, 다음은 비어 있음
            given(teamMapper.existsByJoinCode(any())).willReturn(true, false);

            var result = service.regenerateJoinCode(TEAM_ID, MANAGER_ID);

            assertThat(result.joinCode()).isNotBlank();
            verify(teamMapper).updateJoinCode(any(), any());
        }
    }

    /**
     * 조회는 팀원 전원, 발급은 관리자 — 둘의 권한이 다르다.
     * 코드를 아는 것만으로는 아무도 못 들어오지만(승인이 필요하다),
     * 재발급은 이전 코드를 즉시 끊는 파괴적 동작이다.
     */
    @Nested
    @DisplayName("초대 코드 권한")
    class JoinCodeAccess {

        /** ★ MEMBER 가 팀 화면을 열 때마다 403 을 받던 것을 고쳤다 (2026-08-05). */
        @Test
        @DisplayName("★ 조회는 팀원 전원이다 — requireManage 가 아니라 requireMember 를 탄다")
        void readAllowsAnyMember() {
            given(teamMapper.findJoinCode(TEAM_ID)).willReturn(CODE);

            var result = service.getJoinCode(TEAM_ID, USER_ID);

            assertThat(result.joinCode()).isEqualTo(CODE);
            verify(teamService).requireMember(TEAM_ID, USER_ID);
            verify(teamService, never()).requireManage(any(), any());
        }

        @Test
        @DisplayName("아직 발급 전이면 joinCode 가 null 이다")
        void nullBeforeIssued() {
            given(teamMapper.findJoinCode(TEAM_ID)).willReturn(null);

            assertThat(service.getJoinCode(TEAM_ID, USER_ID).joinCode()).isNull();
        }

        /** 재발급은 이전 코드를 즉시 무효로 만든다 — 아무나 누르면 안 된다. */
        @Test
        @DisplayName("★ 발급·재발급은 관리자 전용으로 남는다")
        void regenerateStillRequiresManage() {
            given(teamMapper.existsByJoinCode(any())).willReturn(false);

            service.regenerateJoinCode(TEAM_ID, MANAGER_ID);

            verify(teamService).requireManage(TEAM_ID, MANAGER_ID);
        }

        @Test
        @DisplayName("남의 팀 코드는 조회되지 않는다")
        void blocksOtherTeam() {
            willThrow(new BusinessException(ErrorCode.FORBIDDEN_TEAM))
                    .given(teamService).requireMember(OTHER_TEAM_ID, USER_ID);

            assertThatThrownBy(() -> service.getJoinCode(OTHER_TEAM_ID, USER_ID))
                    .isInstanceOf(BusinessException.class);
            verify(teamMapper, never()).findJoinCode(any());
        }
    }
}
