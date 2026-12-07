package com.waildscope.backend.domain.gold.dto;

import java.time.LocalDateTime;

/**
 * {@code GET /robots/{robotUid}/telemetry} 한 줄 — 1분 버킷.
 * 원본은 Gold {@code robot_telemetry_minute}.
 *
 * <p>★ <b>{@code observedMinute} 만 UTC 시각이다.</b> 다른 Gold 조회는 KST 발생일({@code date})을
 * 쓰는데 여기만 시각이라, 프론트가 차트 축을 만들 때 두 API 를 같은 방식으로 다루면 9시간이 어긋난다.
 *
 * <p>★ <b>기간이 최대 24시간이다.</b> 로봇당 1440행/일이라 일주일만 잡아도 1만 행이 나간다 —
 * 라인차트가 그릴 수 있는 점의 수를 훨씬 넘고 응답만 커진다 (핸드오프 2.4).
 */
public record RobotTelemetryRow(
        LocalDateTime observedMinute,
        Long sampleCount,
        Long gpsSampleCount,
        Long movingSampleCount,
        Double averageSpeedMps,
        Double maximumSpeedMps,
        Double averageSlopeDeg,
        Double maximumSlopeDeg,
        Double averageTemperatureC,
        Double averageHumidityPercent,
        Double averageBatteryPercent,
        Double minimumBatteryPercent,
        Double averageCpuTemperatureC,
        Double maximumCpuTemperatureC,
        Double lastLatitude,
        Double lastLongitude,
        Double lastSignalStrengthDbm,
        String lastSensorStatus,
        Long warningSampleCount,
        Long criticalSampleCount
) {
}
