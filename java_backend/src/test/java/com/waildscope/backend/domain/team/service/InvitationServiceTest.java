package com.waildscope.backend.domain.team.service;

import com.waildscope.backend.domain.team.dto.CreateInvitationRequest;
import com.waildscope.backend.domain.team.mapper.InvitationMapper;
import com.waildscope.backend.domain.team.mapper.TeamMapper;
import com.waildscope.backend.domain.team.mapper.TeamMemberMapper;
import com.waildscope.backend.domain.team.vo.Invitation;
import com.waildscope.backend.domain.team.vo.InvitationStatus;
import com.waildscope.backend.domain.team.vo.Team;
import com.waildscope.backend.domain.team.vo.TeamRole;
import com.waildscope.backend.domain.user.service.UserService;
import com.waildscope.backend.domain.user.vo.User;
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

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 초대는 "남의 초대를 가로챌 수 있는가"가 가장 중요하다.
 * 만료·중복 판정도 여기서 갈린다.
 */
@ExtendWith(MockitoExtension.class)
class InvitationServiceTest {

    private static final Long TEAM_ID = 1L;
    private static final Long USER_ID = 10L;
    private static final Long INV_ID = 7L;
    private static final String MY_EMAIL = "lee@univ.ac.kr";

    @Mock InvitationMapper invitationMapper;
    @Mock TeamMapper teamMapper;
    @Mock TeamMemberMapper teamMemberMapper;
    @Mock TeamService teamService;
    @Mock UserService userService;
    @InjectMocks InvitationService invitationService;

    private void loginAs(String email) {
        given(userService.getById(USER_ID)).willReturn(User.builder().id(USER_ID).email(email).build());
    }

    private Invitation invitation(String email, InvitationStatus status, LocalDateTime expiresAt) {
        return Invitation.builder()
                .id(INV_ID).teamId(TEAM_ID).email(email).role(TeamRole.MEMBER)
                .status(status).expiresAt(expiresAt)
                .build();
    }

    @Nested
    @DisplayName("수락")
    class Accept {

        @Test
        @DisplayName("정상 수락 — 팀원 추가와 상태 변경이 함께 일어난다")
        void ok() {
            loginAs(MY_EMAIL);
            given(invitationMapper.findById(INV_ID))
                    .willReturn(Optional.of(invitation(MY_EMAIL, InvitationStatus.PENDING,
                            LocalDateTime.now().plusDays(1))));
            given(teamMemberMapper.findRole(TEAM_ID, USER_ID)).willReturn(Optional.empty());
            given(teamMapper.findById(TEAM_ID))
                    .willReturn(Optional.of(Team.builder().id(TEAM_ID).name("산악생태연구팀").build()));

            var result = invitationService.accept(INV_ID, USER_ID);

            assertThat(result.teamId()).isEqualTo(TEAM_ID);
            assertThat(result.role()).isEqualTo(TeamRole.MEMBER);
            verify(teamMemberMapper).insert(any());
            verify(invitationMapper).updateStatus(eqId(), eq(InvitationStatus.ACCEPTED), any());
        }

        /** 이게 뚫리면 invitationId 만 바꿔가며 남의 팀에 들어갈 수 있다. */
        @Test
        @DisplayName("남의 초대는 수락할 수 없다 — 존재를 알리지 않으려고 404 를 준다")
        void cannotAcceptSomeoneElses() {
            loginAs(MY_EMAIL);
            given(invitationMapper.findById(INV_ID))
                    .willReturn(Optional.of(invitation("other@univ.ac.kr", InvitationStatus.PENDING,
                            LocalDateTime.now().plusDays(1))));

            assertThatThrownBy(() -> invitationService.accept(INV_ID, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.INVITATION_NOT_FOUND);
            verify(teamMemberMapper, never()).insert(any());
        }

        @Test
        @DisplayName("이미 처리된 초대도 404 — 재수락으로 상태가 되살아나면 안 된다")
        void alreadyHandled() {
            loginAs(MY_EMAIL);
            given(invitationMapper.findById(INV_ID))
                    .willReturn(Optional.of(invitation(MY_EMAIL, InvitationStatus.ACCEPTED,
                            LocalDateTime.now().plusDays(1))));

            assertThatThrownBy(() -> invitationService.accept(INV_ID, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.INVITATION_NOT_FOUND);
        }

        @Test
        @DisplayName("만료된 초대는 410 INVITATION_EXPIRED")
        void expired() {
            loginAs(MY_EMAIL);
            given(invitationMapper.findById(INV_ID))
                    .willReturn(Optional.of(invitation(MY_EMAIL, InvitationStatus.PENDING,
                            LocalDateTime.now().minusMinutes(1))));

            assertThatThrownBy(() -> invitationService.accept(INV_ID, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.INVITATION_EXPIRED);
            verify(teamMemberMapper, never()).insert(any());
        }

        @Test
        @DisplayName("이미 팀원이면 409 ALREADY_MEMBER")
        void alreadyMember() {
            loginAs(MY_EMAIL);
            given(invitationMapper.findById(INV_ID))
                    .willReturn(Optional.of(invitation(MY_EMAIL, InvitationStatus.PENDING,
                            LocalDateTime.now().plusDays(1))));
            given(teamMemberMapper.findRole(TEAM_ID, USER_ID)).willReturn(Optional.of(TeamRole.MEMBER));

            assertThatThrownBy(() -> invitationService.accept(INV_ID, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ALREADY_MEMBER);
        }

        @Test
        @DisplayName("대소문자가 달라도 본인 초대로 인정한다")
        void emailCaseInsensitive() {
            loginAs("LEE@UNIV.AC.KR");
            given(invitationMapper.findById(INV_ID))
                    .willReturn(Optional.of(invitation(MY_EMAIL, InvitationStatus.PENDING,
                            LocalDateTime.now().plusDays(1))));
            given(teamMemberMapper.findRole(TEAM_ID, USER_ID)).willReturn(Optional.empty());
            given(teamMapper.findById(TEAM_ID))
                    .willReturn(Optional.of(Team.builder().id(TEAM_ID).name("t").build()));

            assertThat(invitationService.accept(INV_ID, USER_ID)).isNotNull();
        }
    }

    @Nested
    @DisplayName("초대 생성")
    class Create {

        @Test
        @DisplayName("이메일을 소문자로 정규화해 저장한다 — 아니면 초대가 영영 안 보인다")
        void normalizesEmail() {
            given(invitationMapper.existsPending(TEAM_ID, MY_EMAIL)).willReturn(false);
            given(teamMemberMapper.existsMemberByEmail(TEAM_ID, MY_EMAIL)).willReturn(false);

            invitationService.create(TEAM_ID, USER_ID,
                    new CreateInvitationRequest("  LEE@Univ.AC.kr  ", TeamRole.MEMBER));

            ArgumentCaptor<Invitation> captor = ArgumentCaptor.forClass(Invitation.class);
            verify(invitationMapper).insert(captor.capture());
            Invitation saved = captor.getValue();

            assertThat(saved.getEmail()).isEqualTo(MY_EMAIL);
            assertThat(saved.getStatus()).isEqualTo(InvitationStatus.PENDING);
            assertThat(saved.getToken()).isNotBlank();          // NOT NULL 컬럼이라 반드시 채워야 한다
            assertThat(saved.getExpiresAt()).isAfter(LocalDateTime.now().plusDays(6));
        }

        /** 허용하면 수락 시점에 uk_team_owner 유니크 제약에 걸려 500 이 난다. */
        @Test
        @DisplayName("OWNER 로는 초대할 수 없다 — 소유권은 양도로만 넘어간다")
        void cannotInviteAsOwner() {
            assertThatThrownBy(() -> invitationService.create(TEAM_ID, USER_ID,
                    new CreateInvitationRequest(MY_EMAIL, TeamRole.OWNER)))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.INVALID_INPUT);
            verify(invitationMapper, never()).insert(any());
        }

        @Test
        @DisplayName("MANAGER 로는 초대할 수 있다")
        void canInviteAsManager() {
            given(teamMemberMapper.existsMemberByEmail(TEAM_ID, MY_EMAIL)).willReturn(false);
            given(invitationMapper.existsPending(TEAM_ID, MY_EMAIL)).willReturn(false);

            invitationService.create(TEAM_ID, USER_ID,
                    new CreateInvitationRequest(MY_EMAIL, TeamRole.MANAGER));

            verify(invitationMapper).insert(any());
        }

        @Test
        @DisplayName("이미 팀원이면 409 ALREADY_MEMBER")
        void alreadyMember() {
            given(teamMemberMapper.existsMemberByEmail(TEAM_ID, MY_EMAIL)).willReturn(true);

            assertThatThrownBy(() -> invitationService.create(TEAM_ID, USER_ID,
                    new CreateInvitationRequest(MY_EMAIL, TeamRole.MEMBER)))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.ALREADY_MEMBER);
            verify(invitationMapper, never()).insert(any());
        }

        @Test
        @DisplayName("대기 중인 초대가 있으면 409 DUPLICATE_INVITATION")
        void duplicate() {
            given(teamMemberMapper.existsMemberByEmail(TEAM_ID, MY_EMAIL)).willReturn(false);
            given(invitationMapper.existsPending(TEAM_ID, MY_EMAIL)).willReturn(true);

            assertThatThrownBy(() -> invitationService.create(TEAM_ID, USER_ID,
                    new CreateInvitationRequest(MY_EMAIL, TeamRole.MEMBER)))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.DUPLICATE_INVITATION);
        }
    }

    @Nested
    @DisplayName("취소")
    class Cancel {

        @Test
        @DisplayName("이미 처리된 초대를 취소하면 404 — updateStatus 가 0행이면 PENDING 이 아니었다는 뜻")
        void alreadyHandled() {
            given(invitationMapper.findById(INV_ID))
                    .willReturn(Optional.of(invitation(MY_EMAIL, InvitationStatus.ACCEPTED, null)));
            given(invitationMapper.updateStatus(any(), any(), any())).willReturn(0);

            assertThatThrownBy(() -> invitationService.cancel(INV_ID, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.INVITATION_NOT_FOUND);
        }
    }

    // BDDMockito 와 이름이 겹치지 않게 감싼다
    private static Long eqId() { return org.mockito.ArgumentMatchers.eq(INV_ID); }
    private static <T> T eq(T value) { return org.mockito.ArgumentMatchers.eq(value); }
}
