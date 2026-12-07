package com.waildscope.backend.domain.gold.dto;

import java.time.LocalDateTime;

/**
 * {@code GET /robots/{robotUid}/faults} 한 줄. 원본은 Gold {@code robot_fault_history}.
 *
 * <p>★ <b>미해제 장애도 여기 들어 있다</b>({@code open=true}, {@code clearedAt=null}).
 * 스냅샷이 전체 교체 방식이라 우리가 행 단위로 병합할 일이 없다 — 다음 스냅샷에서 같은
 * {@code faultId} 가 해제 상태로 오면 통째로 갈린다 (테이블 명세서 10절).
 *
 * <p>같은 고장이 재발하면 <b>{@code faultId} 가 새로 발급된다.</b> 재발 횟수를 세려면
 * {@code faultCode} 로 묶어야 한다.
 *
 * @param open     {@code TINYINT(1)} 이라 드라이버가 {@code Boolean} 으로 읽는다
 * @param severity {@code INFO} / {@code WARNING} / {@code ERROR} / {@code CRITICAL}
 * @param durationMinutes 미해제면 {@code null}. 해제된 것만 모아 평균 내면 MTTR 이다
 */
public record RobotFaultRow(
        String faultId,
        LocalDateTime raisedAt,
        LocalDateTime clearedAt,
        Boolean open,
        Double durationMinutes,
        String severity,
        String faultCode,
        String faultComponent,
        String faultMessage,
        String missionId
) {
}
