package com.waildscope.backend.domain.robot.controller;

import com.waildscope.backend.domain.robot.service.RobotDeviceService;
import com.waildscope.backend.domain.robot.vo.DeviceType;
import com.waildscope.backend.global.livekit.LiveKitToken;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 라파·젯슨이 직접 부르는 LiveKit 장치 토큰 발급. 정본은 docs/LIVEKIT_SYNC.md 4.1.
 *
 * <p><b>경로가 {@code /internal/v1/...} 이다. {@code /api/v1/internal/...} 이 아니다</b> —
 * 필터가 {@code /internal/} 접두사로 내부 경로를 판정한다.
 *
 * <h2>★ 인증 헤더가 없다 (2026-07-31 변경)</h2>
 * 예전에는 장치별 API 키를 Bearer 로 받았는데, 장치에 비밀값을 심는 절차를 없애기로 하면서
 * <b>{@code deviceId} 가 등록돼 있는지만</b> 확인한다.
 *
 * <p>⚠️ <b>그래서 이 경로는 인증이 없다.</b> {@code deviceId} 는 감지 페이로드·S3 객체 키·
 * 로그에 드러나는 공개값이라 비밀번호 역할을 못 한다.
 * <b>네트워크 계층에서 막아야 한다</b> — 라파가 나오는 대역만 열거나 IP 제한을 걸 것.
 * 이게 없으면 {@code JIRI-CAM-01} 같은 값을 아무나 시도할 수 있다.
 *
 * <p>대신 발급되는 토큰은 {@code canSubscribe=false} 라 <b>남의 영상을 볼 수는 없다.</b>
 *
 * <p>응답에 {@code ApiResponse} 봉투를 씌우지 않는다. 다른 내부 API 와 같은 규약이다.
 */
@RestController
@RequestMapping("/internal/v1/devices/{deviceId}/{deviceType}")
@RequiredArgsConstructor
public class InternalRobotDeviceController {

    private final RobotDeviceService robotDeviceService;

    /**
     * 장치 토큰 발급.
     *
     * <p>장치는 <b>부팅 시 한 번만 받아 두면 안 된다.</b> TTL(1시간)이 지나면 재접속에
     * 쓸 수 없으므로 만료 전에 다시 부르는 갱신 루프가 있어야 한다.
     *
     * @param deviceId   엣지 장치 ID (예 {@code JIRI-CAM-01}). 로봇 등록 시 넣은 값
     * @param deviceType {@code PI} | {@code JETSON} (대문자)
     */
    @PostMapping("/token")
    public LiveKitToken issueToken(@PathVariable String deviceId,
                                   @PathVariable DeviceType deviceType) {
        return robotDeviceService.issueDeviceToken(deviceId, deviceType);
    }
}
