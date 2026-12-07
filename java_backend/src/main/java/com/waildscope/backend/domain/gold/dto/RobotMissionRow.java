package com.waildscope.backend.domain.gold.dto;

import java.time.LocalDateTime;

/**
 * {@code GET /robots/{robotUid}/missions} 한 줄. 원본은 Gold {@code robot_mission_history}.
 *
 * <p>★ <b>종료된 임무만 들어 있다.</b> 진행 중인 임무는 여기 없고
 * {@code GET /robots/status} 의 {@code currentMissionId} 쪽에 있다 (테이블 명세서 7절).
 * 두 곳을 합쳐 봐야 "오늘 뭘 했나" 가 완성된다.
 *
 * <p>{@code plannedDistanceM} 과 {@code actualDistanceM} 의 차이가 곧 경로 이탈·중단 폭이다.
 *
 * @param missionStatus {@code MISSION_COMPLETED} / {@code MISSION_FAILED}
 * @param failureCode   실패했을 때만. 예 {@code ROUTE_BLOCKED}. 어휘는 Core AI 가 늘릴 수 있으니
 *                      모르는 값도 그대로 표시할 것
 */
public record RobotMissionRow(
        String missionId,
        LocalDateTime missionStartedAt,
        LocalDateTime missionEndedAt,
        String missionStatus,
        String missionType,
        String routeId,
        Double plannedDistanceM,
        Double actualDistanceM,
        Long durationSeconds,
        String failureCode
) {
}
