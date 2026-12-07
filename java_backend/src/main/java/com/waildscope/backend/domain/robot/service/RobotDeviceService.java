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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 로봇 장치(라파·젯슨)의 LiveKit 입장 토큰. 정본은 docs/LIVEKIT_SYNC.md 4.1.
 *
 * <h2>★ 장치 API 키를 쓰지 않는다 (2026-07-31 변경)</h2>
 * 장치는 {@code deviceId}(예 {@code JIRI-CAM-01}) 만 들고 온다. 서버는 그 값으로
 * {@code robots.device_id} 를 찾아 <b>등록된 로봇인지</b> 확인하고 그 로봇의 룸 토큰을 준다.
 * 장치에 심을 비밀값이 없어 배포·재발급 절차가 통째로 사라진다.
 *
 * <p>⚠️ <b>이건 인증이 아니라 식별이다.</b> {@code deviceId} 는 감지 페이로드·S3 객체 키·
 * 서버 로그에 그대로 드러나는 공개값이다. 아는 사람은 그 룸의 <b>발행</b> 토큰을 받을 수 있다.
 * 그래서 <b>네트워크 계층에서 이 경로를 막아야 한다</b> (보안그룹·WAF).
 *
 * <p>대신 {@code canSubscribe=false} 는 유지한다 — {@code deviceId} 가 새도
 * <b>남의 영상을 훔쳐볼 수는 없다.</b>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RobotDeviceService {

    private final RobotDeviceMapper deviceMapper;
    private final RobotMapper robotMapper;
    private final RobotAccessValidator accessValidator;
    private final LiveKitTokenService liveKitTokenService;

    /**
     * 장치 목록 (팀원이면 조회 가능).
     *
     * <p>행은 장치가 토큰을 처음 받아 갈 때 생긴다 — 사람이 등록하는 절차가 없다.
     * 그래서 <b>목록이 비어 있으면 "아직 한 번도 접속하지 않았다"는 뜻</b>이다.
     */
    public List<RobotDeviceResponse> getDevices(String robotUid, Long userId) {
        Robot robot = accessValidator.requireMember(robotUid, userId);
        return deviceMapper.findByRobotId(robot.getId()).stream()
                .map(device -> new RobotDeviceResponse(
                        device.getDeviceType(),
                        device.getDeviceType().identityOf(robot.getDeviceId()),
                        device.getLastSeenAt(),
                        device.getCreatedAt()))
                .toList();
    }

    /**
     * 장치용 LiveKit 토큰 발급 (라파·젯슨이 직접 호출).
     *
     * <p>로봇에는 로그인한 사람이 없으므로 사용자 인증을 쓰지 않는다.
     * <b>{@code deviceId} 가 등록돼 있는가</b> 하나만 본다.
     *
     * <p>행이 없으면 만든다 — 장치 등록이라는 별도 절차를 두지 않기로 했다.
     * {@code lastSeenAt} 은 <b>장치별 온라인 판정의 유일한 근거</b>다.
     * 로봇은 서버에 다른 요청을 하지 않아서 "살아 있다"는 신호가 이것뿐이다.
     */
    @Transactional
    public LiveKitToken issueDeviceToken(String deviceId, DeviceType deviceType) {
        Robot robot = findRobotOrReject(deviceId);

        // 접속 이력이 곧 생존 신호다. 없으면 만들고 있으면 시각만 갱신한다.
        deviceMapper.upsertLastSeen(RobotDevice.builder()
                .robotId(robot.getId())
                .deviceType(deviceType)
                .build());

        // 룸·identity 는 deviceId 기준이다 (2026-08-04). 라파는 자기 deviceId 만 알면
        // 이 응답의 room 을 그대로 써서 붙을 수 있다 - robotUid 를 몰라도 된다.
        LiveKitToken token = liveKitTokenService.issueDeviceToken(deviceId, deviceType);
        log.info("장치 토큰 발급: deviceId={}, identity={}, expiresAt={}",
                deviceId, token.identity(), token.expiresAt());
        return token;
    }

    /**
     * 등록되지 않은 {@code deviceId} 는 거부한다.
     *
     * <p>404 가 아니라 <b>401</b> 을 준다. 404 면 "그 deviceId 는 없다"가 되어
     * 값을 하나씩 넣어 보며 <b>등록된 장치 목록을 훑을 수 있다.</b>
     * 어차피 비밀값이 아니라 큰 방어는 아니지만, 굳이 알려 줄 이유도 없다.
     */
    private Robot findRobotOrReject(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return robotMapper.findByDeviceId(deviceId)
                .orElseThrow(() -> {
                    log.warn("장치 토큰 발급 거부 — 등록되지 않은 deviceId: {}", deviceId);
                    return new BusinessException(ErrorCode.UNAUTHORIZED);
                });
    }
}
