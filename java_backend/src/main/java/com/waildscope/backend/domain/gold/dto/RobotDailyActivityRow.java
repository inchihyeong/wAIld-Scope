package com.waildscope.backend.domain.gold.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * {@code GET /robots/{robotUid}/daily-activity} 한 줄 — 로봇 하루치 운영 KPI.
 * Gold {@code robot_daily_activity}(임무·명령) + {@code robot_daily_operations}(가동·주행)를 합쳤다.
 *
 * <p>★★ <b>성공률을 우리가 다시 계산하지 않는다. 서버도 프론트도.</b>
 * 분모는 <b>종료된 이벤트만</b>이라 {@code missionStartedCount} 로 나누면 안 된다 —
 * 진행 중인 임무는 성공도 실패도 아니어서, 밤을 넘긴 임무가 있는 날은
 * {@code started > completed + failed} 가 <b>정상</b>이다 (테이블 명세서 8절).
 * Gold 가 계산해 둔 {@code missionSuccessRate} 를 그대로 쓴다.
 *
 * <p>★ <b>종료 이벤트가 없는 날의 성공률은 {@code null} 이지 0% 가 아니다.</b>
 * 0 으로 그리면 "그날 전부 실패했다" 로 읽힌다 — 실제로는 셀 것이 없었던 날이다.
 * 차트에서 그 점은 이어붙이지 말고 끊어야 한다.
 *
 * <p>가동 시간은 {@code lastSampleAt - firstSampleAt} 로 프론트가 만든다. 서버가 분으로 미리
 * 계산하지 않는 이유는 <b>"가동" 의 정의가 화면마다 다를 수 있어서</b>다 —
 * 샘플이 끊긴 구간을 뺄지 말지를 여기서 정해 버리면 되돌릴 수 없다.
 *
 * @param date {@code observed_date}. <b>KST 발생일</b>이다
 */
public record RobotDailyActivityRow(
        LocalDate date,

        // web_robot_daily_activity — 임무·명령·장애
        Long missionStartedCount,
        Long missionCompletedCount,
        Long missionFailedCount,
        Long commandSentCount,
        Long commandAckedCount,
        Long commandFailedCount,
        Double averageCommandLatencyMs,
        Long chargingSessionCount,
        Double chargingDurationMinutes,
        Double completedMissionDistanceM,
        Long faultRaisedCount,
        Long faultClearedCount,
        Long criticalFaultCount,
        Long emergencyStopCount,
        Double missionSuccessRate,
        Double commandSuccessRate,

        // web_robot_daily_operations — 가동·주행. 그날 센서 샘플이 없으면 전부 null
        Long sampleCount,
        LocalDateTime firstSampleAt,
        LocalDateTime lastSampleAt,
        Double odometerDeltaM,
        Double averageSpeedMps,
        Double maximumSpeedMps,
        Double minimumBatteryPercent,
        Double maximumCpuTemperatureC
) {
}
