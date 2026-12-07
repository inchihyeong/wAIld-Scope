package com.waildscope.backend.domain.gold.dto;

import com.waildscope.backend.domain.gold.vo.GoldProjectionRun;

import java.time.LocalDateTime;

/**
 * 이 응답이 <b>어느 스냅샷을 본 것인가</b>. 모든 Gold 조회 응답에 함께 나간다.
 *
 * <p><b>없으면 화면이 거짓말을 한다.</b> Gold 는 실시간이 아니라 Airflow 가 하루 한 번 밀어 주는
 * 스냅샷이라, 값이 몇 시간 전 것일 수 있다. 그런데 응답만 보면 방금 계산한 것과 구분되지 않는다 —
 * 특히 로봇 상태는 "지금 배터리 82%" 로 읽히기 쉬운데 실제로는 {@code generatedAt} 시점의 값이다.
 *
 * <p>파이프라인이 멈췄을 때도 이걸로만 알 수 있다. 스냅샷이 안 들어오면
 * <b>기존 {@code ACTIVE} 가 그대로 남아</b> 화면은 멀쩡한 숫자를 계속 보여준다 —
 * 날짜가 안 바뀌는 것이 유일한 신호다.
 *
 * @param goldRunId   Airflow DAG run 식별자. 장애 문의 때 이 값으로 저쪽 로그를 찾는다
 * @param generatedAt <b>Core AI 가 스냅샷을 만든 시각</b> (UTC). 화면에 "데이터 기준" 으로 쓸 값
 * @param activatedAt 우리가 적재를 끝낸 시각 (UTC). 전송 지연을 볼 때만 쓴다
 */
public record GoldSnapshotMeta(
        String goldRunId,
        LocalDateTime generatedAt,
        LocalDateTime activatedAt
) {

    /** {@code ACTIVE} 스냅샷이 아직 하나도 없으면 {@code null} 이다 — 그때 {@code items} 도 빈 배열이다. */
    public static GoldSnapshotMeta of(GoldProjectionRun run) {
        if (run == null) {
            return null;
        }
        return new GoldSnapshotMeta(run.getGoldRunId(), run.getGeneratedAt(), run.getActivatedAt());
    }
}
