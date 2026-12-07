package com.waildscope.backend.domain.gold.dto;

import java.time.LocalDateTime;

/**
 * {@code GET /robots/status} 한 줄 — 로봇 하나의 현재 상태.
 * Gold {@code robot_latest_status}(센서) + {@code robot_operation_status}(운영)를 합쳤다.
 *
 * <p>★ <b>"현재" 는 지금이 아니라 {@code lastSeenAt}·{@code lastEventAt} 시점이다.</b>
 * 스냅샷이 하루 한 번 들어오므로 화면에 "실시간" 으로 쓰면 안 된다.
 * 얼마나 오래된 값인지는 응답의 {@code snapshot.generatedAt} 으로 판단한다.
 *
 * <p>★ <b>목록은 {@code robots} 에서 나온다</b>(팀 로봇 전부). Gold 쪽은 {@code LEFT JOIN} 이라
 * 스냅샷에 없는 로봇도 이름만 담긴 행으로 나온다 — 그래서 아래 필드가 <b>전부 nullable</b> 이다.
 * 로봇 목록 화면과 행 수가 어긋나지 않게 하려는 것이다. 지금은 로봇 6모델이 전부 비어 있어
 * <b>실제로 전부 null 로 나가는 것이 정상</b>이다.
 *
 * <p>이 값들이 {@code robots.battery_level}·{@code last_lat}·{@code last_lng} 가 늘 NULL 이던
 * 구멍을 메운다 (MQTT 상태 구독이 없어 채울 경로가 없었다).
 *
 * @param onMission  {@code TINYINT(1)} 이라 <b>드라이버가 {@code Boolean} 으로 읽는다</b>
 *                   (Connector/J {@code tinyInt1isBit} 기본값). {@code Integer} 로 두면 매핑에서 터진다
 * @param openFaultCount 미해제 장애 수. 배지에 쓴다. Gold 상 {@code NOT NULL} 이지만
 *                       스냅샷에 그 로봇이 없으면 {@code null} 이다 — 0 과 구분해야 한다
 */
public record RobotStatusRow(
        String robotUid,
        String deviceId,
        String name,

        // web_robot_latest_status — 마지막 센서 샘플
        LocalDateTime lastSeenAt,
        Double latitude,
        Double longitude,
        Double speedMps,
        String motionState,
        Double batteryPercent,
        Double temperatureC,
        Double humidityPercent,
        Double cpuTemperatureC,
        Double signalStrengthDbm,
        String sensorStatus,

        // web_robot_operation_status — 마지막 운영 이벤트
        LocalDateTime lastEventAt,
        String lastEventType,
        Boolean onMission,
        String currentMissionId,
        String currentMissionType,
        LocalDateTime currentMissionStartedAt,
        Boolean charging,
        LocalDateTime chargingStartedAt,
        Long openFaultCount,
        String latestOpenFaultCode,
        String latestOpenFaultSeverity,
        LocalDateTime latestOpenFaultRaisedAt
) {
}
