package com.waildscope.backend.domain.gold.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * Gold 스냅샷 수신 응답. 정본은 계약 4장.
 *
 * <p><b>{@code {success, data, error}} 봉투를 씌우지 않는다.</b> 내부 연동 경로는
 * 평평한 snake_case 객체를 그대로 반환한다 (CORE_AI_SYNC.md 3.4). Airflow 가 이 모양으로
 * 파싱하도록 짜여 있어서, 봉투를 씌우면 저쪽이 우리 사정 때문에 바뀐다.
 *
 * @param status     계약 5장의 상태. 성공 응답은 항상 {@code ACTIVE} 다
 * @param loadedRows 모델별 <b>실제로 적재한</b> 행 수. 요청의 {@code row_count} 와 대조해
 *                   저쪽이 유실을 감지할 수 있게 한다
 */
public record GoldSnapshotResponse(

        @JsonProperty("gold_run_id")
        String goldRunId,

        @JsonProperty("status")
        String status,

        @JsonProperty("loaded_rows")
        Map<String, Integer> loadedRows,

        @JsonProperty("activated_at")
        LocalDateTime activatedAt
) {
}
