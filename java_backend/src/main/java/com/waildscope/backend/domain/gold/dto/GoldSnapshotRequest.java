package com.waildscope.backend.domain.gold.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * Core AI Airflow 가 보내는 Gold 스냅샷 1건. 정본은
 * docs/other/Java-Gold-스냅샷-연동-계약.md (v4) 3.1.
 *
 * <p><b>필드가 snake_case 다.</b> 다른 API 와 달리 이 경로는 계약이 정한 이름을 그대로 쓴다 —
 * 우리가 봉투를 씌우거나 이름을 바꾸면 Airflow 쪽 코드가 우리 사정 때문에 바뀐다.
 * 이름 규칙을 자동 변환에 맡기지 않고 {@link JsonProperty} 로 못 박은 이유는,
 * 전역 전략을 바꾸면 <b>다른 API 응답까지 같이 바뀌기</b> 때문이다.
 *
 * <p><b>rows 를 타입 있는 DTO 로 받지 않는다.</b> 아홉 모델 합쳐 컬럼이 150개 가까운데
 * 수신부는 값을 해석하지 않고 저장만 한다. 컬럼 이름·타입은 {@code GoldModel} 표 하나에
 * 두고 거기서 검증·변환한다 — 그쪽 주석 참고.
 *
 * @param goldRunId     Airflow DAG run 식별자. <b>멱등 키</b>다. 같은 run 재시도는 같은 값이 온다
 * @param schemaVersion 계약 버전. 지금은 {@code 4} 만 받는다 — 모르는 버전을 받아 저장하면
 *                      컬럼이 어긋난 채로 쌓인다
 * @param contentSha256 <b>재계산해서 검증하지 않는다</b> (CORE_AI_SYNC.md 6.2-2).
 *                      Jackson 과 Python 의 float 직렬화가 달라 정상 요청이 409 로 튕긴다.
 *                      저장해 두고 "같은 run_id 로 다른 내용이 왔는가" 판정에만 쓴다
 * @param models        아홉 모델. 키가 하나라도 빠지면 400 이다
 */
public record GoldSnapshotRequest(

        @JsonProperty("gold_run_id")
        @NotBlank @Size(max = 100)
        String goldRunId,

        @JsonProperty("schema_version")
        @NotNull
        Integer schemaVersion,

        @JsonProperty("generated_at")
        OffsetDateTime generatedAt,

        @JsonProperty("source")
        @Size(max = 50)
        String source,

        @JsonProperty("content_sha256")
        @Size(max = 64)
        String contentSha256,

        @JsonProperty("models")
        @NotNull
        Map<String, ModelPayload> models
) {

    /**
     * 모델 하나의 페이로드.
     *
     * @param rowCount 수신 후 대조용. 실제 적재 행 수와 다르면 400 이다
     * @param columns  <b>Java 가 모르는 schema 변경을 감지하는 메타데이터</b>다.
     *                 ⚠️ 빈 모델은 {@code []} 로 온다 (계약 3.1 예시) —
     *                 그래서 컬럼 검증은 <b>행이 있을 때만</b> 돌려야 한다.
     *                 안 그러면 로봇 6모델이 비어 있는 지금 전부 400 으로 튕긴다
     * @param rows     JSON 객체 목록. 값 해석은 {@code GoldRowConverter} 가 한다
     */
    public record ModelPayload(

            @JsonProperty("row_count")
            Integer rowCount,

            @JsonProperty("columns")
            List<String> columns,

            @JsonProperty("rows")
            List<Map<String, Object>> rows
    ) {

        public List<String> safeColumns() {
            return columns == null ? List.of() : columns;
        }

        public List<Map<String, Object>> safeRows() {
            return rows == null ? List.of() : rows;
        }

        /** {@code row_count} 가 없으면 실제 행 수를 믿는다. 대조 자체를 못 하는 것보다 낫다. */
        public int declaredRowCount() {
            return rowCount == null ? safeRows().size() : rowCount;
        }
    }
}
