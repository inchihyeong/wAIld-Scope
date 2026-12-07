package com.waildscope.backend.domain.robot.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * robot_devices 테이블에 대응하는 POJO. 로봇 1대에 유닛 2대(라파 PI / 젯슨 JETSON)가 달린다.
 *
 * <p><b>{@code robots} 와 중복이 아니라 1:N 이다.</b> 장치마다 LiveKit identity 가 다르고,
 * API 키가 달라야 하며(젯슨 키가 새도 라파는 안전해야 한다), 온라인 상태도 따로다 —
 * 라파는 살아 있는데 젯슨만 죽는 게 정상 상황이라 {@code robots.last_seen_at} 하나로는 표현이 안 된다.
 *
 * <p>★ <b>비밀값을 담지 않는다 (2026-07-31).</b> 장치별 API 키를 없애고
 * {@code deviceId} 로 등록 여부만 확인하기로 했다. 이 테이블에 남는 건
 * "어떤 유닛이 언제 붙었나" 뿐이다.
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RobotDevice {
    private Long id;
    private Long robotId;
    private DeviceType deviceType;
    private LocalDateTime lastSeenAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime deletedAt;
}
