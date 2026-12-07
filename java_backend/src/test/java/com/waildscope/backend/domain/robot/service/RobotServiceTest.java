package com.waildscope.backend.domain.robot.service;

import com.waildscope.backend.domain.control.mapper.ControlSessionMapper;
import com.waildscope.backend.domain.control.mqtt.RobotCommandPublisher;
import com.waildscope.backend.domain.control.vo.ActiveSession;
import com.waildscope.backend.domain.robot.dto.CreateRobotRequest;
import com.waildscope.backend.domain.robot.dto.ForceReleaseResponse;
import com.waildscope.backend.domain.robot.dto.RobotCreatedResponse;
import com.waildscope.backend.domain.robot.dto.RobotDetailResponse;
import com.waildscope.backend.domain.robot.mapper.RobotMapper;
import com.waildscope.backend.domain.robot.vo.Robot;
import com.waildscope.backend.domain.team.service.TeamService;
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
import org.springframework.dao.DuplicateKeyException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * 틀리면 사고가 나는 것들만 검증한다 —
 * 조종 중 삭제 차단, 강제 회수의 멱등성·순서, uid 충돌 재시도.
 */
@ExtendWith(MockitoExtension.class)
class RobotServiceTest {

    private static final Long TEAM_ID = 1L;
    private static final Long ROBOT_ID = 7L;
    private static final Long USER_ID = 10L;
    private static final String UID = "robot-001";
    /** ★ MQTT 토픽 키는 deviceId 다 (2026-08-04). robotUid 로 쏘면 라파가 구독하지 않는다. */
    private static final String DEVICE_ID = "JIRI-CAM-01";

    @Mock RobotMapper robotMapper;
    @Mock ControlSessionMapper controlSessionMapper;
    @Mock RobotAccessValidator accessValidator;
    @Mock TeamService teamService;
    @Mock RobotCommandPublisher commandPublisher;
    @InjectMocks RobotService robotService;

    private Robot robot() {
        return Robot.builder().id(ROBOT_ID).teamId(TEAM_ID).robotUid(UID).deviceId(DEVICE_ID)
                .name("1번 산악로봇").build();
    }

    @Nested
    @DisplayName("등록")
    class Create {

        @Test
        @DisplayName("robotUid 는 서버가 만든다 — 사람이 넣으면 중복·오타로 MQTT 토픽이 충돌한다")
        void generatesUid() {
            given(robotMapper.findNextUidSequence()).willReturn(4);

            RobotCreatedResponse response = robotService.create(
                    new CreateRobotRequest(TEAM_ID, "4번 계곡로봇", null), USER_ID);

            assertThat(response.robotUid()).isEqualTo("robot-004");
            verify(teamService).requireManage(TEAM_ID, USER_ID);
        }

        @Test
        @DisplayName("deviceId 는 사람이 넣는다 — 값을 정하는 쪽이 상류(Core AI)라 서버가 못 만든다")
        void acceptsDeviceId() {
            given(robotMapper.findNextUidSequence()).willReturn(4);

            RobotCreatedResponse response = robotService.create(
                    new CreateRobotRequest(TEAM_ID, "4번 계곡로봇", "JIRI-CAM-04"), USER_ID);

            assertThat(response.deviceId()).isEqualTo("JIRI-CAM-04");
        }

        @Test
        @DisplayName("deviceId 없이도 등록된다 — 엣지 장치를 아직 안 붙인 로봇이 있다")
        void allowsMissingDeviceId() {
            given(robotMapper.findNextUidSequence()).willReturn(4);

            RobotCreatedResponse response = robotService.create(
                    new CreateRobotRequest(TEAM_ID, "4번 계곡로봇", null), USER_ID);

            assertThat(response.deviceId()).isNull();
        }

        @Test
        @DisplayName("동시 등록으로 uid 가 겹치면 다시 뽑아 재시도한다")
        void retriesOnUidCollision() {
            given(robotMapper.findNextUidSequence()).willReturn(4, 5);
            willThrow(new DuplicateKeyException("uk_robots_uid"))
                    .willDoNothing()
                    .given(robotMapper).insert(any(Robot.class));

            RobotCreatedResponse response = robotService.create(
                    new CreateRobotRequest(TEAM_ID, "4번 계곡로봇", null), USER_ID);

            assertThat(response.robotUid()).isEqualTo("robot-005");
        }

        @Test
        @DisplayName("★ deviceId 중복은 409 다 — uid 재시도 루프에 삼켜져 500 이 되면 안 된다")
        void duplicateDeviceIdIsConflict() {
            given(robotMapper.findNextUidSequence()).willReturn(4);
            willThrow(new DuplicateKeyException("Duplicate entry 'JIRI-CAM-01' for key 'uk_robots_device'"))
                    .given(robotMapper).insert(any(Robot.class));

            assertThatThrownBy(() -> robotService.create(
                    new CreateRobotRequest(TEAM_ID, "x", "JIRI-CAM-01"), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.DUPLICATE_DEVICE_ID);

            // 고칠 수 있는 입력 오류라 재시도할 이유가 없다. 한 번만 시도한다.
            verify(robotMapper, times(1)).insert(any(Robot.class));
        }

        @Test
        @DisplayName("계속 충돌하면 500 으로 끊는다 — 무한 재시도하지 않는다")
        void givesUpAfterRetries() {
            given(robotMapper.findNextUidSequence()).willReturn(4);
            willThrow(new DuplicateKeyException("uk_robots_uid"))
                    .given(robotMapper).insert(any(Robot.class));

            assertThatThrownBy(() ->
                    robotService.create(new CreateRobotRequest(TEAM_ID, "x", null), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.INTERNAL_ERROR);
        }
    }

    @Nested
    @DisplayName("수정")
    class Update {

        @Test
        @DisplayName("deviceId 를 나중에 채울 수 있다 — 로봇 먼저 만들고 장치는 나중에 붙는 게 정상 순서다")
        void fillsDeviceIdLater() {
            given(accessValidator.requireManage(UID, USER_ID)).willReturn(robot());
            given(robotMapper.findDetailByUid(UID, USER_ID))
                    .willReturn(Optional.of(mock(RobotDetailResponse.class)));

            robotService.update(UID, "1번 산악로봇", "JIRI-CAM-01", USER_ID);

            verify(robotMapper).update(UID, "1번 산악로봇", "JIRI-CAM-01");
        }

        @Test
        @DisplayName("deviceId 가 null 이면 그대로 넘긴다 — 매퍼가 SET 절에서 빼 기존 값을 지킨다")
        void keepsDeviceIdWhenNull() {
            given(accessValidator.requireManage(UID, USER_ID)).willReturn(robot());
            given(robotMapper.findDetailByUid(UID, USER_ID))
                    .willReturn(Optional.of(mock(RobotDetailResponse.class)));

            robotService.update(UID, "새 이름", null, USER_ID);

            verify(robotMapper).update(UID, "새 이름", null);
        }

        /**
         * ★ {@code deviceId} 는 LiveKit 룸 이름이자 MQTT 토픽 키다. 바꾸면 로봇이
         * <b>옛 토픽을 구독한 채</b> 남아 START 도 estop 도 못 받고 시청자와 다른 룸에 들어간다.
         * 셋 다 에러가 안 나고 "안 된다" 로만 보여서, 바뀐 뒤에는 원인을 찾기가 매우 어렵다.
         */
        @Test
        @DisplayName("★ 이미 정해진 deviceId 는 바꿀 수 없다 — 로봇이 옛 토픽에 남는다")
        void rejectsDeviceIdChange() {
            given(accessValidator.requireManage(UID, USER_ID)).willReturn(robot());

            assertThatThrownBy(() -> robotService.update(UID, "x", "JIRI-CAM-02", USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.INVALID_INPUT);

            verify(robotMapper, never()).update(anyString(), anyString(), anyString());
        }

        /** 같은 값을 다시 보내는 건 변경이 아니다. 여기서 막으면 이름도 못 고친다. */
        @Test
        @DisplayName("같은 deviceId 를 다시 보내면 통과한다 — 이름만 바꾸는 요청이 막히면 안 된다")
        void allowsSameDeviceId() {
            given(accessValidator.requireManage(UID, USER_ID)).willReturn(robot());
            given(robotMapper.findDetailByUid(UID, USER_ID))
                    .willReturn(Optional.of(mock(RobotDetailResponse.class)));

            robotService.update(UID, "새 이름", DEVICE_ID, USER_ID);

            verify(robotMapper).update(UID, "새 이름", DEVICE_ID);
        }

        /**
         * 비어 있던 값을 채우는 건 허용한다 — 등록 필수로 바뀌기 전에 만들어진 옛 로봇이
         * 남아 있고, 그건 아직 어느 토픽에도 묶여 있지 않아 위험이 없다.
         */
        @Test
        @DisplayName("비어 있던 deviceId 는 채울 수 있다 — 옛 로봇을 살리는 유일한 경로다")
        void allowsFillingNullDeviceId() {
            Robot noDevice = Robot.builder()
                    .id(ROBOT_ID).teamId(TEAM_ID).robotUid(UID).name("옛 로봇").build();
            given(accessValidator.requireManage(UID, USER_ID)).willReturn(noDevice);
            given(robotMapper.findDetailByUid(UID, USER_ID))
                    .willReturn(Optional.of(mock(RobotDetailResponse.class)));

            robotService.update(UID, "옛 로봇", "JIRI-CAM-09", USER_ID);

            verify(robotMapper).update(UID, "옛 로봇", "JIRI-CAM-09");
        }

        /** 채우는 경로에서는 여전히 남의 장치와 부딪힐 수 있다. 그건 409 여야 한다. */
        @Test
        @DisplayName("남의 로봇 deviceId 를 채워 넣으려 하면 409")
        void duplicateDeviceIdIsConflict() {
            Robot noDevice = Robot.builder()
                    .id(ROBOT_ID).teamId(TEAM_ID).robotUid(UID).name("옛 로봇").build();
            given(accessValidator.requireManage(UID, USER_ID)).willReturn(noDevice);
            willThrow(new DuplicateKeyException("Duplicate entry for key 'uk_robots_device'"))
                    .given(robotMapper).update(UID, "x", "JIRI-CAM-02");

            assertThatThrownBy(() -> robotService.update(UID, "x", "JIRI-CAM-02", USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.DUPLICATE_DEVICE_ID);
        }
    }

    @Nested
    @DisplayName("삭제")
    class Delete {

        @Test
        @DisplayName("조종 중인 로봇은 삭제할 수 없다 — 관리 대상이 아닌데 움직이는 로봇이 된다")
        void rejectsWhileOccupied() {
            given(accessValidator.requireManage(UID, USER_ID)).willReturn(robot());
            given(controlSessionMapper.findLiveByRobotId(ROBOT_ID))
                    .willReturn(Optional.of(new ActiveSession(512L, 20L, "이박사")));

            assertThatThrownBy(() -> robotService.delete(UID, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.CONTROL_OCCUPIED);

            verify(robotMapper, never()).softDelete(UID);
        }

        @Test
        @DisplayName("점유가 없으면 소프트 삭제한다 — 감지 이력은 남는다")
        void softDeletes() {
            given(accessValidator.requireManage(UID, USER_ID)).willReturn(robot());
            given(controlSessionMapper.findLiveByRobotId(ROBOT_ID)).willReturn(Optional.empty());

            robotService.delete(UID, USER_ID);

            verify(robotMapper).softDelete(UID);
        }
    }

    @Nested
    @DisplayName("강제 회수 (비상구)")
    class ForceRelease {

        @Test
        @DisplayName("OWNER 만 회수할 수 있다")
        void requiresOwner() {
            given(accessValidator.requireOwner(UID, USER_ID))
                    .willThrow(new BusinessException(ErrorCode.REQUIRE_OWNER));

            assertThatThrownBy(() -> robotService.forceRelease(UID, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.REQUIRE_OWNER);
        }

        @Test
        @DisplayName("세션을 닫은 뒤에 정지를 보낸다 — 순서가 반대면 옛 조종자의 MOVE 가 뒤에 도착한다")
        void closesSessionBeforeStopping() {
            given(accessValidator.requireOwner(UID, USER_ID)).willReturn(robot());
            given(controlSessionMapper.findLiveByRobotId(ROBOT_ID))
                    .willReturn(Optional.of(new ActiveSession(512L, 20L, "이박사")));
            given(controlSessionMapper.forceRelease(512L)).willReturn(1);

            ForceReleaseResponse response = robotService.forceRelease(UID, USER_ID);

            InOrder order = Mockito.inOrder(controlSessionMapper, commandPublisher);
            order.verify(controlSessionMapper).forceRelease(512L);
            order.verify(commandPublisher).publishEstop(DEVICE_ID);

            assertThat(response.releasedSessionId()).isEqualTo(512L);
            assertThat(response.releasedFrom()).isEqualTo("이박사");
        }

        @Test
        @DisplayName("★ 정지는 estop 으로 나간다 — cmd 토픽은 LiveKit 전환으로 폐기돼 아무도 안 듣는다")
        void stopsViaEstopTopic() {
            given(accessValidator.requireOwner(UID, USER_ID)).willReturn(robot());
            given(controlSessionMapper.findLiveByRobotId(ROBOT_ID)).willReturn(Optional.empty());

            robotService.forceRelease(UID, USER_ID);

            verify(commandPublisher).publishEstop(DEVICE_ID);
        }

        @Test
        @DisplayName("해제할 세션이 없어도 성공이다 — 비상구는 멱등해야 한다")
        void idempotentWhenNothingToRelease() {
            given(accessValidator.requireOwner(UID, USER_ID)).willReturn(robot());
            given(controlSessionMapper.findLiveByRobotId(ROBOT_ID)).willReturn(Optional.empty());

            ForceReleaseResponse response = robotService.forceRelease(UID, USER_ID);

            assertThat(response.releasedSessionId()).isNull();
            assertThat(response.releasedFrom()).isNull();
            // 세션이 없어도 정지는 보낸다 — 로봇이 마지막 명령으로 굴러가고 있을 수 있다
            verify(commandPublisher).publishEstop(DEVICE_ID);
        }

        @Test
        @DisplayName("다른 관리자가 먼저 회수했으면 내가 회수했다고 보고하지 않는다")
        void doesNotClaimAnotherAdminsRelease() {
            given(accessValidator.requireOwner(UID, USER_ID)).willReturn(robot());
            given(controlSessionMapper.findLiveByRobotId(ROBOT_ID))
                    .willReturn(Optional.of(new ActiveSession(512L, 20L, "이박사")));
            given(controlSessionMapper.forceRelease(512L)).willReturn(0);   // 이미 닫힘

            ForceReleaseResponse response = robotService.forceRelease(UID, USER_ID);

            assertThat(response.releasedSessionId()).isNull();
            verify(commandPublisher).publishEstop(DEVICE_ID);
        }

        @Test
        @DisplayName("★ 브로커가 죽어 정지가 안 나가도 회수는 성공한다 — 예외가 나가면 트랜잭션이 말려 세션이 되살아난다")
        void doesNotRollBackWhenStopFails() {
            given(accessValidator.requireOwner(UID, USER_ID)).willReturn(robot());
            given(controlSessionMapper.findLiveByRobotId(ROBOT_ID))
                    .willReturn(Optional.of(new ActiveSession(512L, 20L, "이박사")));
            given(controlSessionMapper.forceRelease(512L)).willReturn(1);
            willThrow(new BusinessException(ErrorCode.INTERNAL_ERROR))
                    .given(commandPublisher).publishEstop(DEVICE_ID);

            ForceReleaseResponse response = robotService.forceRelease(UID, USER_ID);

            assertThat(response.releasedSessionId()).isEqualTo(512L);
        }
    }
}
