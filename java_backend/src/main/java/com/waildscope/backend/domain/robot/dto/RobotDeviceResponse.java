package com.waildscope.backend.domain.robot.dto;

import com.waildscope.backend.domain.robot.vo.DeviceType;

import java.time.LocalDateTime;

/**
 * 장치 목록 응답. <b>API 키는 담지 않는다</b> — 해시만 갖고 있어 되돌릴 수도 없다.
 *
 * @param identity   LiveKit 참가자 이름({@code robot-001-drive}). 프론트가 이 값으로 트랙을 고른다
 * @param lastSeenAt 마지막 토큰 발급 시각. <b>장치별 온라인 판정의 유일한 근거</b>다.
 *                   장치가 갱신 루프를 도는 한 주기적으로 갱신된다. null 이면 한 번도 붙은 적이 없다
 */
public record RobotDeviceResponse(
        DeviceType deviceType,
        String identity,
        LocalDateTime lastSeenAt,
        LocalDateTime createdAt
) {}
