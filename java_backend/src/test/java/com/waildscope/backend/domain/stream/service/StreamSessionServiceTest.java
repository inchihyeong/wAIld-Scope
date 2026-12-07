package com.waildscope.backend.domain.stream.service;

import com.waildscope.backend.domain.control.mqtt.RobotCommandPublisher;
import com.waildscope.backend.domain.robot.mapper.RobotMapper;
import com.waildscope.backend.domain.robot.service.RobotAccessValidator;
import com.waildscope.backend.domain.robot.vo.DeviceType;
import com.waildscope.backend.domain.robot.vo.Robot;
import com.waildscope.backend.domain.stream.dto.StreamSessionResponse;
import com.waildscope.backend.domain.stream.mapper.StreamSessionMapper;
import com.waildscope.backend.domain.stream.vo.StreamSession;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import com.waildscope.backend.global.livekit.LiveKitToken;
import com.waildscope.backend.global.livekit.LiveKitTokenService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 틀리면 사고가 나는 것들만 검증한다.
 *
 * <p>여기서 "사고" 는 두 방향이다 —
 * <b>START 를 놓치면 영상이 영영 안 나오고</b>(에러도 안 난다),
 * <b>STOP 을 놓치면 아무도 안 보는데 로봇이 계속 송출한다</b>(배터리·요금).
 * 그리고 조종권은 워치독 확인 전까지 절대 열리면 안 된다 (B-3).
 */
@ExtendWith(MockitoExtension.class)
class StreamSessionServiceTest {

    private static final Long ROBOT_ID = 7L;
    private static final Long USER_ID = 10L;
    private static final String UID = "robot-001";
    /** ★ LiveKit 룸 이름은 deviceId 다 (2026-08-04). robotUid 와 헷갈리지 말 것. */
    private static final String DEVICE_ID = "JIRI-CAM-01";

    @Mock StreamSessionMapper sessionMapper;
    @Mock RobotMapper robotMapper;
    @Mock RobotAccessValidator accessValidator;
    @Mock LiveKitTokenService liveKitTokenService;
    @Mock RobotCommandPublisher commandPublisher;
    @InjectMocks StreamSessionService service;

    private final LiveKitToken token = new LiveKitToken(
            "jwt", "wss://x.livekit.cloud", DEVICE_ID, "user-10", LocalDateTime.now());

    private Robot robot() {
        return Robot.builder().id(ROBOT_ID).teamId(1L).robotUid(UID).deviceId(DEVICE_ID)
                .name("1번 산악로봇").build();
    }

    private void givenViewerToken() {
        given(liveKitTokenService.issueViewerToken(DEVICE_ID, USER_ID, true)).willReturn(token);
    }

    @Nested
    @DisplayName("시청 시작")
    class Start {

        @Test
        @DisplayName("첫 시청자면 라파를 깨운다 — 안 보내면 방이 비어 영상이 영영 안 나온다")
        void wakesRobotForFirstViewer() {
            given(accessValidator.requireMember(UID, USER_ID)).willReturn(robot());
            given(sessionMapper.countAlive(ROBOT_ID)).willReturn(0, 1);
            givenViewerToken();

            StreamSessionResponse response = service.startOrRenew(UID, USER_ID);

            verify(commandPublisher).publishStreamStart(eq(DEVICE_ID), any());
            assertThat(response.viewerCount()).isEqualTo(1);
        }

        /**
         * ★ START 에 실리는 건 <b>장치(PI) 토큰</b>이지 시청자 토큰이 아니다.
         *
         * <p>시청자 토큰은 {@code canPublish=false} 라, 잘못 실으면 라파가 붙기는 하는데
         * <b>영상을 못 올린다</b> — 프론트는 "연결 중"에서 멈추고 에러는 아무 데도 안 난다.
         */
        @Test
        @DisplayName("★ START 에 싣는 건 장치(PI) 토큰이다 — 시청자 토큰을 실으면 발행 권한이 없다")
        void wakesWithDeviceToken() {
            given(accessValidator.requireMember(UID, USER_ID)).willReturn(robot());
            given(sessionMapper.countAlive(ROBOT_ID)).willReturn(0, 1);
            givenViewerToken();
            LiveKitToken deviceToken = new LiveKitToken(
                    "device-jwt", "wss://x.livekit.cloud", DEVICE_ID, "JIRI-CAM-01-drive", LocalDateTime.now());
            given(liveKitTokenService.issueDeviceToken(DEVICE_ID, DeviceType.PI)).willReturn(deviceToken);

            service.startOrRenew(UID, USER_ID);

            verify(commandPublisher).publishStreamStart(DEVICE_ID, deviceToken);
        }

        @Test
        @DisplayName("이미 보는 사람이 있으면 깨우지 않는다 — 라파는 이미 붙어 있다")
        void doesNotWakeWhenAlreadyStreaming() {
            given(accessValidator.requireMember(UID, USER_ID)).willReturn(robot());
            given(sessionMapper.countAlive(ROBOT_ID)).willReturn(1, 2);
            givenViewerToken();

            service.startOrRenew(UID, USER_ID);

            verify(commandPublisher, never()).publishStreamStart(any(), any());
            verify(commandPublisher, never()).publishStreamStop(any());
        }

        @Test
        @DisplayName("세션을 넣은 뒤에 START 를 보낸다 — 순서가 반대면 아무도 안 보는 채로 송출이 남는다")
        void savesSessionBeforeWaking() {
            given(accessValidator.requireMember(UID, USER_ID)).willReturn(robot());
            given(sessionMapper.countAlive(ROBOT_ID)).willReturn(0, 1);
            givenViewerToken();

            service.startOrRenew(UID, USER_ID);

            InOrder order = Mockito.inOrder(sessionMapper, commandPublisher);
            order.verify(sessionMapper).startOrRenew(any(StreamSession.class));
            order.verify(commandPublisher).publishStreamStart(eq(DEVICE_ID), any());
        }

        /**
         * ★ 조종은 2026-08-04 에 열렸다 (B-3 워치독 확인 완료).
         *
         * <p><b>응답 필드와 토큰이 반드시 같이 움직여야 한다.</b> 응답만 true 면 프론트는
         * 조작 UI 를 열어 주는데 토큰에 {@code canPublishData} 가 없어 명령이 안 나간다 —
         * 사용자에겐 "조종은 되는데 로봇이 안 움직인다" 로 보이고 에러는 아무 데도 안 난다.
         * 반대로 토큰만 true 면 UI 는 잠겨 있는데 권한은 열려 있다.
         */
        @Test
        @DisplayName("★ 조종권을 준다 — 응답과 토큰이 같이 열려야 한다 (B-3 통과)")
        void grantsControl() {
            given(accessValidator.requireMember(UID, USER_ID)).willReturn(robot());
            given(sessionMapper.countAlive(ROBOT_ID)).willReturn(0, 1);
            givenViewerToken();

            StreamSessionResponse response = service.startOrRenew(UID, USER_ID);

            assertThat(response.canControl()).isTrue();
            verify(liveKitTokenService).issueViewerToken(DEVICE_ID, USER_ID, true);
        }

        /**
         * ★ 룸 이름이 {@code robotUid} 면 라파와 <b>다른 방</b>에 들어간다.
         * 에러 없이 "영상이 안 나온다" 로만 보이는 종류라 여기서 못 박는다.
         */
        @Test
        @DisplayName("★ 시청자 토큰의 룸은 deviceId 다 — robotUid 면 라파와 다른 방에 들어간다")
        void viewerTokenUsesDeviceIdAsRoom() {
            given(accessValidator.requireMember(UID, USER_ID)).willReturn(robot());
            given(sessionMapper.countAlive(ROBOT_ID)).willReturn(0, 1);
            givenViewerToken();

            StreamSessionResponse response = service.startOrRenew(UID, USER_ID);

            assertThat(response.room()).isEqualTo(DEVICE_ID);
            verify(liveKitTokenService, never()).issueViewerToken(eq(UID), any(), anyBoolean());
        }

        @Test
        @DisplayName("남의 팀 로봇은 볼 수 없다")
        void requiresMember() {
            given(accessValidator.requireMember(UID, USER_ID))
                    .willThrow(new BusinessException(ErrorCode.FORBIDDEN_TEAM));

            assertThatThrownBy(() -> service.startOrRenew(UID, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN_TEAM);

            verify(sessionMapper, never()).startOrRenew(any());
        }
    }

    @Nested
    @DisplayName("시청 종료")
    class End {

        @Test
        @DisplayName("마지막 시청자가 나가면 라파를 재운다 — 안 보내면 아무도 안 보는데 계속 송출한다")
        void stopsWhenLastViewerLeaves() {
            given(accessValidator.requireMember(UID, USER_ID)).willReturn(robot());
            given(sessionMapper.countAlive(ROBOT_ID)).willReturn(0);

            service.end(UID, USER_ID);

            verify(commandPublisher).publishStreamStop(DEVICE_ID);
        }

        @Test
        @DisplayName("아직 보는 사람이 남아 있으면 재우지 않는다")
        void keepsStreamingForRemainingViewers() {
            given(accessValidator.requireMember(UID, USER_ID)).willReturn(robot());
            given(sessionMapper.countAlive(ROBOT_ID)).willReturn(2);

            service.end(UID, USER_ID);

            verify(commandPublisher, never()).publishStreamStart(any(), any());
            verify(commandPublisher, never()).publishStreamStop(any());
        }

        @Test
        @DisplayName("세션을 닫은 뒤에 센다 — 먼저 세면 방금 나간 본인이 남아 있는 것으로 잡힌다")
        void closesSessionBeforeCounting() {
            given(accessValidator.requireMember(UID, USER_ID)).willReturn(robot());
            given(sessionMapper.countAlive(ROBOT_ID)).willReturn(0);

            service.end(UID, USER_ID);

            InOrder order = Mockito.inOrder(sessionMapper);
            order.verify(sessionMapper).end(ROBOT_ID, USER_ID, "USER_END");
            order.verify(sessionMapper).countAlive(ROBOT_ID);
        }

        @Test
        @DisplayName("이미 끝난 세션에 다시 불러도 성공이고 STOP 은 다시 나간다 — 누락이 중복보다 비싸다")
        void idempotent() {
            given(accessValidator.requireMember(UID, USER_ID)).willReturn(robot());
            given(sessionMapper.end(ROBOT_ID, USER_ID, "USER_END")).willReturn(0);
            given(sessionMapper.countAlive(ROBOT_ID)).willReturn(0);

            service.end(UID, USER_ID);

            verify(commandPublisher).publishStreamStop(DEVICE_ID);
        }
    }

    @Nested
    @DisplayName("LiveKit webhook 퇴장")
    class EndByParticipant {

        @Test
        @DisplayName("사용자가 나가면 그 세션을 닫고 아무도 없으면 재운다")
        void closesUserSession() {
            given(robotMapper.findByDeviceId(DEVICE_ID)).willReturn(Optional.of(robot()));
            given(sessionMapper.countAlive(ROBOT_ID)).willReturn(0);

            service.endByParticipant(DEVICE_ID, "user-10");

            verify(sessionMapper).end(ROBOT_ID, USER_ID, "PARTICIPANT_LEFT");
            verify(commandPublisher).publishStreamStop(DEVICE_ID);
        }

        @Test
        @DisplayName("★ 장치가 나간 건 무시한다 — 라파가 순단됐다고 남의 시청 세션을 닫으면 안 된다")
        void ignoresDeviceParticipant() {
            service.endByParticipant(DEVICE_ID, "JIRI-CAM-01-drive");

            verify(robotMapper, never()).findByDeviceId(any());
            verify(sessionMapper, never()).end(any(), any(), any());
        }

        @Test
        @DisplayName("규칙에 없는 identity 도 조용히 무시한다 — 예외를 던지면 webhook 이 재시도로 쌓인다")
        void ignoresUnknownIdentity() {
            service.endByParticipant(DEVICE_ID, "user-notanumber");

            verify(sessionMapper, never()).end(any(), any(), any());
        }

        @Test
        @DisplayName("삭제된 로봇의 룸이면 아무 일도 하지 않는다")
        void ignoresUnknownRobot() {
            given(robotMapper.findByDeviceId("JIRI-CAM-99")).willReturn(Optional.empty());

            service.endByParticipant("JIRI-CAM-99", "user-10");

            verify(sessionMapper, never()).end(any(), any(), any());
            verify(commandPublisher, never()).publishStreamStart(any(), any());
            verify(commandPublisher, never()).publishStreamStop(any());
        }

        @Test
        @DisplayName("아직 보는 사람이 남아 있으면 재우지 않는다")
        void keepsStreamingForOthers() {
            given(robotMapper.findByDeviceId(DEVICE_ID)).willReturn(Optional.of(robot()));
            given(sessionMapper.countAlive(ROBOT_ID)).willReturn(1);

            service.endByParticipant(DEVICE_ID, "user-10");

            verify(commandPublisher, never()).publishStreamStart(any(), any());
            verify(commandPublisher, never()).publishStreamStop(any());
        }
    }
}
