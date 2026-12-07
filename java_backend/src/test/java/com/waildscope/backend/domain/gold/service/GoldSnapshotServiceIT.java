package com.waildscope.backend.domain.gold.service;

import com.waildscope.backend.domain.gold.dto.GoldSnapshotRequest;
import com.waildscope.backend.domain.gold.dto.GoldSnapshotResponse;
import com.waildscope.backend.domain.gold.vo.GoldModel;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Gold 스냅샷 수신을 <b>실제 MySQL 로</b> 확인한다.
 *
 * <p>단위 테스트로는 대신할 수 없다. 이 기능의 위험한 부분이 전부 SQL 쪽이다 —
 * {@code ${}} 로 꽂는 동적 테이블·컬럼, <b>컬럼과 값의 순서 일치</b>, null 이 섞인 bulk insert,
 * 시각의 UTC 정규화. 매퍼를 목으로 세우면 넷 다 검증되지 않는다.
 *
 * <p><b>쓰기는 전부 롤백된다</b> ({@code @Transactional}).
 */
@SpringBootTest
@Transactional
class GoldSnapshotServiceIT {

    private static final String RUN = "gold-it-0001";

    @Autowired GoldSnapshotService service;
    @Autowired JdbcTemplate jdbcTemplate;

    /** 아홉 모델을 전부 담되 지정한 것만 행을 채운다. 계약은 키 아홉 개를 모두 요구한다. */
    private static GoldSnapshotRequest request(String runId, String sha,
                                               Map<GoldModel, List<Map<String, Object>>> filled) {
        Map<String, GoldSnapshotRequest.ModelPayload> models = new LinkedHashMap<>();
        for (GoldModel model : GoldModel.values()) {
            List<Map<String, Object>> rows = filled.getOrDefault(model, List.of());
            models.put(model.payloadKey(), new GoldSnapshotRequest.ModelPayload(
                    rows.size(),
                    // ★ 빈 모델은 columns 를 [] 로 보낸다 (계약 3.1 예시).
                    rows.isEmpty() ? List.of() : model.columnNames(),
                    rows));
        }
        return new GoldSnapshotRequest(runId, 4,
                OffsetDateTime.parse("2026-08-04T01:18:53+00:00"), "clickhouse", sha, models);
    }

    private static Map<String, Object> speciesRow(String date, String species, long count) {
        Map<String, Object> row = new HashMap<>();
        row.put("observed_date", date);
        row.put("device_id", "JIRI-CAM-01");
        row.put("species", species);
        row.put("analysis_status", "COMPLETED");
        row.put("identity_status", "NEW");
        row.put("observation_count", count);
        row.put("species_confidence_sum", 2.73);
        row.put("species_confidence_count", 3);
        row.put("average_species_confidence", 0.91);
        row.put("identity_similarity_sum", 0.0);
        row.put("identity_similarity_count", 0);
        row.put("average_identity_similarity", null);   // nullable 이 실제로 들어가는지 본다
        row.put("matched_count", 0);
        row.put("new_count", 3);
        row.put("uncertain_count", 0);
        return row;
    }

    private long countRows(String table, String runId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE gold_run_id = ?", Long.class, runId);
        return count == null ? 0 : count;
    }

    @Test
    @DisplayName("스냅샷을 적재하고 ACTIVE 로 전환한다")
    void ingestsAndActivates() {
        GoldSnapshotResponse response = service.ingest(request(RUN, "sha-a",
                Map.of(GoldModel.DAILY_SPECIES_METRICS, List.of(speciesRow("2026-07-27", "dog", 3)))));

        assertThat(response.goldRunId()).isEqualTo(RUN);
        assertThat(response.status()).isEqualTo("ACTIVE");
        assertThat(response.activatedAt()).isNotNull();
        assertThat(response.loadedRows()).containsEntry("daily_species_metrics", 1);
        // 아홉 키가 전부 응답에 있어야 저쪽이 대조할 수 있다
        assertThat(response.loadedRows()).hasSize(GoldModel.values().length);

        assertThat(countRows("web_daily_species_summary", RUN)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM gold_projection_runs WHERE gold_run_id = ?", String.class, RUN))
                .isEqualTo("ACTIVE");
    }

    /**
     * ★★ <b>이 테스트가 이 파일의 핵심이다.</b> 값은 컬럼 <b>이름이 아니라 순서</b>로 붙는다.
     * {@code GoldModel.columns()} 순서가 어긋나면 값이 엉뚱한 컬럼에 들어가는데,
     * 타입만 맞으면 DB 도 막지 않아 <b>조용히 틀린 데이터</b>가 쌓인다.
     */
    @Test
    @DisplayName("★ 값이 이름대로 제 컬럼에 들어간다 — 순서가 어긋나면 조용히 틀린다")
    void mapsValuesToCorrectColumns() {
        service.ingest(request(RUN, "sha-a",
                Map.of(GoldModel.DAILY_SPECIES_METRICS, List.of(speciesRow("2026-07-27", "water_deer", 7)))));

        Map<String, Object> saved = jdbcTemplate.queryForMap(
                "SELECT observed_date, device_id, species, observation_count,"
                        + " species_confidence_count, average_identity_similarity, new_count"
                        + " FROM web_daily_species_summary WHERE gold_run_id = ?", RUN);

        assertThat(saved.get("observed_date")).hasToString("2026-07-27");
        assertThat(saved.get("device_id")).isEqualTo("JIRI-CAM-01");
        assertThat(saved.get("species")).isEqualTo("water_deer");
        assertThat(((Number) saved.get("observation_count")).longValue()).isEqualTo(7);
        assertThat(((Number) saved.get("species_confidence_count")).longValue()).isEqualTo(3);
        // nullable 컬럼이 실제로 null 로 들어갔는지 (jdbcTypeForNull 설정이 없으면 여기서 터진다)
        assertThat(saved.get("average_identity_similarity")).isNull();
        assertThat(((Number) saved.get("new_count")).longValue()).isEqualTo(3);
    }

    /** 오프셋이 붙은 시각을 UTC 로 정규화한다. 안 하면 9시간 밀린 값이 쌓인다. */
    @Test
    @DisplayName("타임스탬프를 UTC 로 정규화한다 — KST 로 와도 어긋나지 않는다")
    void normalizesTimestampsToUtc() {
        Map<String, Object> status = new HashMap<>();
        status.put("device_id", "JIRI-CAM-01");
        status.put("last_seen_at", "2026-08-04T22:29:00.142000+09:00");   // KST
        status.put("battery_percent", 87.5);
        status.put("motion_state", "MOVING");

        service.ingest(request(RUN, "sha-a", Map.of(GoldModel.ROBOT_LATEST_STATUS, List.of(status))));

        assertThat(jdbcTemplate.queryForObject(
                "SELECT last_seen_at FROM web_robot_latest_status WHERE gold_run_id = ?",
                String.class, RUN))
                .startsWith("2026-08-04 13:29:00");   // +09:00 → UTC
    }

    /**
     * 0/1 정수를 그대로 받는다 (계약은 true/false 가 아니라 정수라고 못 박았다).
     *
     * <p>⚠️ <b>읽을 때는 {@code Boolean} 으로 돌아온다.</b> 컬럼이 {@code TINYINT(1)} 이고
     * Connector/J 가 기본({@code tinyInt1isBit=true})으로 그걸 불리언으로 매핑하기 때문이다.
     * 저장은 0/1 이 맞고 값도 정확한데 <b>꺼낼 때 타입이 바뀐다</b> —
     * 나중에 조회 API 를 붙일 때 DTO 필드를 {@code Integer} 로 두면 여기서 걸린다.
     */
    @Test
    @DisplayName("is_open 0/1 이 그대로 저장된다 (읽을 때는 Boolean 이다)")
    void storesBooleanAsZeroOne() {
        Map<String, Object> fault = new HashMap<>();
        fault.put("fault_id", "f-1");
        fault.put("device_id", "JIRI-CAM-01");
        fault.put("raised_at", "2026-08-04T01:00:00+00:00");
        fault.put("cleared_at", null);
        fault.put("is_open", 1);
        fault.put("severity", "CRITICAL");

        service.ingest(request(RUN, "sha-a", Map.of(GoldModel.ROBOT_FAULT_HISTORY, List.of(fault))));

        // 저장된 실제 값이 1 인지는 숫자로 캐스팅해서 본다 (드라이버 매핑을 우회).
        assertThat(jdbcTemplate.queryForObject(
                "SELECT is_open + 0 FROM web_robot_fault_history WHERE gold_run_id = ?",
                Integer.class, RUN)).isEqualTo(1);
        // 그대로 읽으면 Boolean 이다 — 위 주석 참고.
        assertThat(jdbcTemplate.queryForMap(
                "SELECT is_open, cleared_at FROM web_robot_fault_history WHERE gold_run_id = ?", RUN))
                .containsEntry("is_open", true)
                .containsEntry("cleared_at", null);
    }

    /**
     * ★ Airflow 는 같은 DAG run 을 최대 3회 재시도하고 <b>재시도에도 같은 run id</b> 를 쓴다.
     * 두 번째 요청이 행을 두 배로 만들면 통계가 통째로 틀어진다.
     */
    @Test
    @DisplayName("같은 run 을 다시 보내도 행이 늘지 않는다 (멱등)")
    void isIdempotentForSameRun() {
        GoldSnapshotRequest req = request(RUN, "sha-a",
                Map.of(GoldModel.DAILY_SPECIES_METRICS, List.of(speciesRow("2026-07-27", "dog", 3))));

        service.ingest(req);
        GoldSnapshotResponse second = service.ingest(req);

        assertThat(second.status()).isEqualTo("ACTIVE");
        assertThat(countRows("web_daily_species_summary", RUN)).isEqualTo(1);
        // 재응답도 실제 행 수를 준다 - 0 을 주면 저쪽의 row_count 대조가 무의미해진다
        assertThat(second.loadedRows()).containsEntry("daily_species_metrics", 1);
    }

    /** 같은 run id 로 내용이 다르면 덮어쓰지 않는다. 계약 4장이 자동 덮어쓰기를 금지한다. */
    @Test
    @DisplayName("같은 run id 에 다른 내용이 오면 409")
    void rejectsSameRunWithDifferentContent() {
        service.ingest(request(RUN, "sha-a",
                Map.of(GoldModel.DAILY_SPECIES_METRICS, List.of(speciesRow("2026-07-27", "dog", 3)))));

        assertThatThrownBy(() -> service.ingest(request(RUN, "sha-DIFFERENT",
                Map.of(GoldModel.DAILY_SPECIES_METRICS, List.of(speciesRow("2026-07-27", "dog", 99))))))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.GOLD_RUN_CONFLICT);
    }

    /**
     * ★ 새 스냅샷이 오면 이전 세대는 내려가야 한다. 안 내려가면 ACTIVE 가 둘이 되어
     * 조회가 어느 쪽을 볼지 정해지지 않는다.
     */
    @Test
    @DisplayName("새 스냅샷이 활성화되면 이전 세대는 내려가고 행도 정리된다")
    void supersedesPreviousGeneration() {
        service.ingest(request(RUN, "sha-a",
                Map.of(GoldModel.DAILY_SPECIES_METRICS, List.of(speciesRow("2026-07-27", "dog", 3)))));
        service.ingest(request("gold-it-0002", "sha-b",
                Map.of(GoldModel.DAILY_SPECIES_METRICS, List.of(speciesRow("2026-07-28", "dog", 5)))));

        Long activeCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM gold_projection_runs WHERE status = 'ACTIVE'", Long.class);
        assertThat(activeCount).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT gold_run_id FROM gold_projection_runs WHERE status = 'ACTIVE'", String.class))
                .isEqualTo("gold-it-0002");
        // 옛 세대의 행은 조회되지 않으므로 지운다 (텔레메트리는 로봇당 1440행/일이다)
        assertThat(countRows("web_daily_species_summary", RUN)).isZero();
        assertThat(countRows("web_daily_species_summary", "gold-it-0002")).isEqualTo(1);
    }

    /**
     * ★ 로봇 6모델이 전부 비어 있는 게 지금 정상이다. 빈 모델은 {@code columns: []} 로 오는데,
     * 행이 없을 때도 컬럼을 검사하면 <b>매 요청이 400</b> 이 된다.
     */
    @Test
    @DisplayName("빈 모델(columns=[])이 섞여 있어도 통과한다 — 지금 로봇 6모델이 그 상태다")
    void acceptsEmptyModels() {
        GoldSnapshotResponse response = service.ingest(request(RUN, "sha-a",
                Map.of(GoldModel.DAILY_SPECIES_METRICS, List.of(speciesRow("2026-07-27", "dog", 3)))));

        assertThat(response.loadedRows()).containsEntry("robot_telemetry_minute", 0);
        assertThat(response.loadedRows()).containsEntry("robot_fault_history", 0);
    }
}
