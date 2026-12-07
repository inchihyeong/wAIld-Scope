package com.waildscope.backend.domain.robot.service;

import com.waildscope.backend.domain.robot.dto.RobotDeviceResponse;
import com.waildscope.backend.domain.robot.mapper.RobotDeviceMapper;
import com.waildscope.backend.domain.robot.mapper.RobotMapper;
import com.waildscope.backend.domain.robot.vo.DeviceType;
import com.waildscope.backend.domain.robot.vo.Robot;
import com.waildscope.backend.domain.robot.vo.RobotDevice;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import com.waildscope.backend.global.livekit.LiveKitToken;
import com.waildscope.backend.global.livekit.LiveKitTokenService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 틀리면 사고가 나는 것들만 검증한다.
 *
 * <p>장치 API 키를 없애면서(2026-07-31) 인증은 <b>"등록된 deviceId 인가" 하나</b>가 됐다.
 * 그래서 여기서 지킬 것은 셋이다 —
 * 미등록 {@code deviceId} 를 막는 것, <b>룸을 deviceId 가 가리키는 로봇으로 정확히 여는 것</b>,
 * 그리고 접속 시각을 남겨 온라인 판정이 성립하게 하는 것.
 */
@ExtendWith(MockitoExtension.class)
class RobotDeviceServiceTest {

    private static final Long ROBOT_ID = 7L;
    private static final Long USER_ID = 10L;
    private static final String UID = "robot-001";
    private static final String DEVICE_ID = "JIRI-CAM-01";

    @Mock RobotDeviceMapper deviceMapper;
    @Mock RobotMapper robotMapper;
    @Mock RobotAccessValidator accessValidator;
    @Mock LiveKitTokenService liveKitTokenService;
    @InjectMocks RobotDeviceService service;

    private final LiveKitToken token = new LiveKitToken(
            "jwt", "wss://x.livekit.cloud", DEVICE_ID, "JIRI-CAM-01-drive", LocalDateTime.now());

    private Robot robot() {
        return Robot.builder()
                .id(ROBOT_ID).teamId(1L).robotUid(UID).deviceId(DEVICE_ID).name("1번 산악로봇").build();
    }

    @Nested
    @DisplayName("장치 토큰 발급")
    class IssueDeviceToken {

        @Test
        @DisplayName("등록된 deviceId 면 그 로봇의 룸 토큰을 준다")
        void issuesForRegisteredDevice() {
            given(robotMapper.findByDeviceId(DEVICE_ID)).willReturn(Optional.of(robot()));
            given(liveKitTokenService.issueDeviceToken(DEVICE_ID, DeviceType.PI)).willReturn(token);

            LiveKitToken issued = service.issueDeviceToken(DEVICE_ID, DeviceType.PI);

            assertThat(issued).isEqualTo(token);
        }

        /**
         * ★ 룸 이름은 <b>{@code deviceId} 그대로</b>다 (2026-08-04, {@code robotUid} 에서 변경).
         *
         * <p>이래야 라파가 <b>서버에 묻지 않고도 자기 방을 안다</b> — {@code robotUid} 는
         * 서버가 채번한 값이라 장치가 모른다. 여기서 로봇의 {@code robotUid} 로 방을 열면
         * 프론트(deviceId 룸)와 라파가 <b>서로 다른 방</b>에 들어가고, 에러 없이
         * "영상이 안 나온다" 로만 보인다.
         */
        @Test
        @DisplayName("★ 룸은 deviceId 그대로다 — robotUid 로 열면 프론트와 다른 방이 된다")
        void opensRoomNamedByDeviceId() {
            Robot other = Robot.builder()
                    .id(9L).teamId(1L).robotUid("robot-003").deviceId(DEVICE_ID).build();
            given(robotMapper.findByDeviceId(DEVICE_ID)).willReturn(Optional.of(other));
            given(liveKitTokenService.issueDeviceToken(DEVICE_ID, DeviceType.PI)).willReturn(token);

            service.issueDeviceToken(DEVICE_ID, DeviceType.PI);

            verify(liveKitTokenService).issueDeviceToken(DEVICE_ID, DeviceType.PI);
            verify(liveKitTokenService, never()).issueDeviceToken(eq("robot-003"), any());
        }

        @Test
        @DisplayName("미등록 deviceId 는 401 이다 — 404 면 값을 넣어보며 등록 목록을 훑을 수 있다")
        void rejectsUnknownDevice() {
            given(robotMapper.findByDeviceId("NO-SUCH")).willReturn(Optional.empty());

            assertThatThrownBy(() -> service.issueDeviceToken("NO-SUCH", DeviceType.PI))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.UNAUTHORIZED);

            verify(liveKitTokenService, never()).issueDeviceToken(any(), any());
        }

        @Test
        @DisplayName("deviceId 가 비어 있으면 조회조차 하지 않는다")
        void rejectsBlankDeviceId() {
            assertThatThrownBy(() -> service.issueDeviceToken("  ", DeviceType.PI))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.UNAUTHORIZED);

            verify(robotMapper, never()).findByDeviceId(any());
        }

        @Test
        @DisplayName("접속 시각을 남긴다 — 장치별 온라인 판정의 유일한 근거다")
        void recordsLastSeen() {
            given(robotMapper.findByDeviceId(DEVICE_ID)).willReturn(Optional.of(robot()));
            given(liveKitTokenService.issueDeviceToken(DEVICE_ID, DeviceType.JETSON)).willReturn(token);

            service.issueDeviceToken(DEVICE_ID, DeviceType.JETSON);

            ArgumentCaptor<RobotDevice> captor = ArgumentCaptor.forClass(RobotDevice.class);
            verify(deviceMapper).upsertLastSeen(captor.capture());
            assertThat(captor.getValue().getRobotId()).isEqualTo(ROBOT_ID);
            assertThat(captor.getValue().getDeviceType()).isEqualTo(DeviceType.JETSON);
        }
    }

    @Nested
    @DisplayName("장치 목록")
    class GetDevices {

        @Test
        @DisplayName("팀원이면 조회할 수 있고 identity 는 서버가 만든다")
        void mapsIdentity() {
            given(accessValidator.requireMember(UID, USER_ID)).willReturn(robot());
            given(deviceMapper.findByRobotId(ROBOT_ID)).willReturn(List.of(
                    RobotDevice.builder().deviceType(DeviceType.PI).build(),
                    RobotDevice.builder().deviceType(DeviceType.JETSON).build()));

            List<RobotDeviceResponse> devices = service.getDevices(UID, USER_ID);

            assertThat(devices).extracting(RobotDeviceResponse::identity)
                    .containsExactly("JIRI-CAM-01-drive", "JIRI-CAM-01-vision");
        }

        @Test
        @DisplayName("남의 팀 로봇은 볼 수 없다")
        void requiresMember() {
            given(accessValidator.requireMember(UID, USER_ID))
                    .willThrow(new BusinessException(ErrorCode.FORBIDDEN_TEAM));

            assertThatThrownBy(() -> service.getDevices(UID, USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN_TEAM);
        }
    }
}
