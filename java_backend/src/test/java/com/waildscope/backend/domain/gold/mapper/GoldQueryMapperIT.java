package com.waildscope.backend.domain.gold.mapper;

import com.waildscope.backend.domain.gold.dto.RobotDailyActivityRow;
import com.waildscope.backend.domain.gold.dto.RobotFaultRow;
import com.waildscope.backend.domain.gold.dto.RobotStatusRow;
import com.waildscope.backend.domain.gold.dto.RobotTelemetryRow;
import com.waildscope.backend.domain.gold.dto.SpeciesGridRow;
import com.waildscope.backend.domain.gold.dto.SpeciesSummaryRow;
import com.waildscope.backend.domain.gold.vo.GoldProjectionRun;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Gold 조회 쿼리를 <b>실제 MySQL 로</b> 확인한다.
 *
 * <p>단위 테스트로는 대신할 수 없다. 이 기능에서 <b>틀리면 조용히 사고가 나는 것이 전부 SQL 쪽</b>이다:
 * <ul>
 *   <li><b>세대 필터</b> — 빠뜨리면 옛 스냅샷이 더해져 숫자가 두 배가 된다</li>
 *   <li><b>팀 조인</b> — 빠뜨리면 남의 팀 로봇 데이터가 그대로 나간다</li>
 *   <li><b>평균 재집계</b> — {@code AVG(average_*)} 로 쓰면 표본 수가 다른 행이 같은 무게로 들어간다</li>
 *   <li><b>{@code LEFT JOIN} 의 {@code ON} vs {@code WHERE}</b> — 헷갈리면 로봇 목록이 통째로 사라진다</li>
 *   <li><b>{@code TINYINT(1)} → {@code Boolean}</b> — 매핑이 어긋나면 실행 시점에 터진다</li>
 * </ul>
 * 매퍼를 목으로 세우면 다섯 다 검증되지 않는다.
 *
 * <p><b>쓰기는 전부 롤백된다</b> ({@code @Transactional}).
 */
@SpringBootTest
@Transactional
class GoldQueryMapperIT {

    private static final String ACTIVE_RUN = "gold-query-it-active";
    private static final String OLD_RUN = "gold-query-it-old";
    private static final String DEVICE = "IT-CAM-01";
    private static final String OTHER_DEVICE = "IT-CAM-02";
    private static final LocalDate DAY = LocalDate.parse("2026-08-03");

    @Autowired GoldQueryMapper mapper;
    @Autowired JdbcTemplate jdbc;

    private Long teamId;
    private Long otherTeamId;

    @BeforeEach
    void setUp() {
        Long userId = insertUser();
        teamId = insertTeam(userId, "IT 관측팀");
        otherTeamId = insertTeam(userId, "IT 남의팀");

        insertRobot(teamId, "it-robot-001", DEVICE, "1번 로봇");
        insertRobot(otherTeamId, "it-robot-002", OTHER_DEVICE, "남의 팀 로봇");

        // 로컬 DB 에 손으로 넣어 본 ACTIVE 스냅샷이 남아 있으면 findActiveRun 이 그걸 집는다.
        // 롤백되므로 개발자의 데이터를 실제로 건드리지는 않는다.
        jdbc.update("UPDATE gold_projection_runs SET status = 'SUPERSEDED' WHERE status = 'ACTIVE'");

        insertRun(ACTIVE_RUN, GoldProjectionRun.ACTIVE);
        insertRun(OLD_RUN, GoldProjectionRun.SUPERSEDED);
    }

    // ---------------------------------------------------------------- 세대·팀 격리

    @Test
    @DisplayName("★ ACTIVE 가 아닌 세대의 행은 섞이지 않는다 - 안 걸면 숫자가 두 배가 된다")
    void ignoresOtherGenerations() {
        insertSpeciesRow(ACTIVE_RUN, DAY, DEVICE, "water_deer", "NEW", 10, 9.1, 10);
        insertSpeciesRow(OLD_RUN, DAY, DEVICE, "water_deer", "NEW", 10, 9.1, 10);

        List<SpeciesSummaryRow> rows = mapper.speciesSummary(
                ACTIVE_RUN, teamId, DAY, DAY, null, null, "SPECIES");

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).observationCount()).isEqualTo(10);
    }

    @Test
    @DisplayName("★ 남의 팀 로봇의 관측은 나오지 않는다")
    void isolatesTeams() {
        insertSpeciesRow(ACTIVE_RUN, DAY, DEVICE, "water_deer", "NEW", 3, 2.7, 3);
        insertSpeciesRow(ACTIVE_RUN, DAY, OTHER_DEVICE, "water_deer", "NEW", 99, 90.0, 99);

        List<SpeciesSummaryRow> mine = mapper.speciesSummary(
                ACTIVE_RUN, teamId, DAY, DAY, null, null, "SPECIES");
        List<SpeciesSummaryRow> theirs = mapper.speciesSummary(
                ACTIVE_RUN, otherTeamId, DAY, DAY, null, null, "SPECIES");

        assertThat(mine).singleElement()
                .extracting(SpeciesSummaryRow::observationCount).isEqualTo(3L);
        assertThat(theirs).singleElement()
                .extracting(SpeciesSummaryRow::observationCount).isEqualTo(99L);
    }

    @Test
    @DisplayName("소프트 삭제된 로봇의 관측은 나오지 않는다")
    void excludesDeletedRobots() {
        insertSpeciesRow(ACTIVE_RUN, DAY, DEVICE, "water_deer", "NEW", 3, 2.7, 3);
        jdbc.update("UPDATE robots SET deleted_at = UTC_TIMESTAMP() WHERE device_id = ?", DEVICE);

        assertThat(mapper.speciesSummary(ACTIVE_RUN, teamId, DAY, DAY, null, null, "SPECIES"))
                .isEmpty();
    }

    @Test
    @DisplayName("runId 가 null 이면 0행이다 - ACTIVE 스냅샷이 없을 때의 경로")
    void emptyWhenNoActiveRun() {
        insertSpeciesRow(ACTIVE_RUN, DAY, DEVICE, "water_deer", "NEW", 3, 2.7, 3);

        assertThat(mapper.speciesSummary(null, teamId, DAY, DAY, null, null, "SPECIES")).isEmpty();
    }

    // ---------------------------------------------------------------- 평균 재집계

    /**
     * ★ 이 테스트가 이 파일에서 가장 중요하다.
     *
     * <p>관측 300건짜리 행(신뢰도 0.90)과 1건짜리 행(0.10)을 합친다.
     * <b>{@code AVG(average_species_confidence)} 면 0.50</b> 이 나오는데, 이는 1건이 300건과
     * 같은 무게로 들어간 값이라 <b>틀렸다.</b> 가중 평균은 0.8973 이다.
     * 두 값이 눈에 띄게 다른 표본을 일부러 골랐다 — 비슷하면 회귀가 통과해 버린다.
     */
    @Test
    @DisplayName("★ 신뢰도를 sum/count 로 재집계한다 (AVG(average_*) 가 아니다)")
    void recomputesWeightedAverage() {
        insertSpeciesRow(ACTIVE_RUN, DAY, DEVICE, "water_deer", "NEW", 300, 270.0, 300);
        insertSpeciesRow(ACTIVE_RUN, DAY, DEVICE, "water_deer", "MATCHED", 1, 0.10, 1);

        List<SpeciesSummaryRow> rows = mapper.speciesSummary(
                ACTIVE_RUN, teamId, DAY, DAY, null, null, "SPECIES");

        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.observationCount()).isEqualTo(301);
            assertThat(row.averageSpeciesConfidence()).isEqualByComparingTo("0.8973");
        });
    }

    /** 표본이 0이면 0.0 이 아니라 null 이어야 한다 — 저신뢰 필터에 걸리면 안 된다. */
    @Test
    @DisplayName("신뢰도 표본이 없으면 null 이다 (0.0 이 아니다)")
    void nullAverageWhenNoSamples() {
        insertSpeciesRow(ACTIVE_RUN, DAY, DEVICE, "water_deer", "NEW", 3, 0.0, 0);

        assertThat(mapper.speciesSummary(ACTIVE_RUN, teamId, DAY, DAY, null, null, "SPECIES"))
                .singleElement()
                .extracting(SpeciesSummaryRow::averageSpeciesConfidence).isNull();
    }

    // ---------------------------------------------------------------- groupBy 세 축

    /**
     * 세 축이 각각 다른 SQL 을 만든다. 고르지 않은 축은 {@code CAST(NULL AS ...)} 로 채우는데,
     * 타입 캐스트를 빠뜨리면 {@code LocalDate} 변환에서 터지므로 실제로 매핑해 봐야 안다.
     */
    @Test
    @DisplayName("groupBy 세 축이 각각 도는가 - 고르지 않은 축은 null 이다")
    void groupsByEachAxis() {
        insertSpeciesRow(ACTIVE_RUN, DAY, DEVICE, "water_deer", "NEW", 3, 2.7, 3);
        insertSpeciesRow(ACTIVE_RUN, DAY.plusDays(1), DEVICE, "wild_boar", "NEW", 5, 4.0, 5);

        List<SpeciesSummaryRow> byDate = mapper.speciesSummary(
                ACTIVE_RUN, teamId, DAY, DAY.plusDays(1), null, null, "DATE");
        assertThat(byDate).hasSize(2);
        assertThat(byDate.get(0).date()).isEqualTo(DAY);
        assertThat(byDate.get(0).species()).isNull();
        assertThat(byDate.get(0).deviceId()).isNull();

        List<SpeciesSummaryRow> bySpecies = mapper.speciesSummary(
                ACTIVE_RUN, teamId, DAY, DAY.plusDays(1), null, null, "SPECIES");
        assertThat(bySpecies).hasSize(2);
        // 많은 순 정렬이라 wild_boar(5) 가 먼저다
        assertThat(bySpecies.get(0).species()).isEqualTo("wild_boar");
        assertThat(bySpecies.get(0).date()).isNull();

        List<SpeciesSummaryRow> byDevice = mapper.speciesSummary(
                ACTIVE_RUN, teamId, DAY, DAY.plusDays(1), null, null, "DEVICE");
        assertThat(byDevice).singleElement().satisfies(row -> {
            assertThat(row.deviceId()).isEqualTo(DEVICE);
            assertThat(row.robotUid()).isEqualTo("it-robot-001");
            assertThat(row.observationCount()).isEqualTo(8);
            assertThat(row.date()).isNull();
        });
    }

    /** 기간은 양끝 포함이다. 반열림으로 짜면 마지막 날이 통째로 빠져 사용자가 하루를 잃는다. */
    @Test
    @DisplayName("기간은 양끝을 포함한다")
    void rangeIsInclusive() {
        insertSpeciesRow(ACTIVE_RUN, DAY, DEVICE, "water_deer", "NEW", 1, 0.9, 1);
        insertSpeciesRow(ACTIVE_RUN, DAY.plusDays(2), DEVICE, "water_deer", "NEW", 1, 0.9, 1);

        assertThat(mapper.speciesSummary(ACTIVE_RUN, teamId, DAY, DAY.plusDays(2),
                null, null, "SPECIES"))
                .singleElement().extracting(SpeciesSummaryRow::observationCount).isEqualTo(2L);
    }

    // ---------------------------------------------------------------- 지도 격자

    @Test
    @DisplayName("격자는 날짜를 가로질러 합친다")
    void gridSumsAcrossDates() {
        insertGridRow(ACTIVE_RUN, DAY, DEVICE, "water_deer", 35.3200, 127.7300, 3, 3);
        insertGridRow(ACTIVE_RUN, DAY.plusDays(1), DEVICE, "water_deer", 35.3200, 127.7300, 2, 1);

        List<SpeciesGridRow> rows = mapper.speciesGrid(
                ACTIVE_RUN, teamId, DAY, DAY.plusDays(1), null, null);

        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.latitudeGrid()).isEqualByComparingTo("35.3200");
            assertThat(row.observationCount()).isEqualTo(5);
            assertThat(row.identifiedObservationCount()).isEqualTo(4);
        });
    }

    // ---------------------------------------------------------------- 로봇 상태

    /**
     * ★ {@code gold_run_id} 조건이 {@code ON} 절에 있어야 한다.
     *
     * <p>{@code WHERE} 로 내리면 {@code LEFT JOIN} 이 {@code INNER JOIN} 으로 무너져
     * 스냅샷에 없는 로봇이 통째로 사라진다 — 로봇 6모델이 전부 비어 있는 지금이 정확히 그 상황이라,
     * 잘못 짰으면 <b>로봇 관리 화면이 빈 목록</b>이 됐을 것이다.
     */
    @Test
    @DisplayName("★ Gold 에 없는 로봇도 행으로 나온다 (LEFT JOIN 이 무너지지 않는가)")
    void keepsRobotsMissingFromSnapshot() {
        List<RobotStatusRow> rows = mapper.robotStatuses(ACTIVE_RUN, teamId);

        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.robotUid()).isEqualTo("it-robot-001");
            assertThat(row.name()).isEqualTo("1번 로봇");
            assertThat(row.lastSeenAt()).isNull();
            assertThat(row.openFaultCount()).isNull();
        });
    }

    /** ★ {@code TINYINT(1)} 은 드라이버가 {@code Boolean} 으로 읽는다. {@code Integer} 면 여기서 터진다. */
    @Test
    @DisplayName("★ 운영 상태의 0/1 컬럼이 Boolean 으로 매핑된다")
    void mapsTinyIntToBoolean() {
        jdbc.update("""
                INSERT INTO web_robot_operation_status
                    (gold_run_id, device_id, last_event_at, last_event_type, is_on_mission,
                     current_mission_id, is_charging, open_fault_count, latest_open_fault_code,
                     latest_open_fault_severity)
                VALUES (?, ?, ?, 'MISSION_STARTED', 1, 'mission-1', 0, 2, 'MOTOR_OVERCURRENT', 'ERROR')
                """, ACTIVE_RUN, DEVICE, LocalDateTime.parse("2026-08-03T05:00:00"));

        assertThat(mapper.robotStatuses(ACTIVE_RUN, teamId)).singleElement().satisfies(row -> {
            assertThat(row.onMission()).isTrue();
            assertThat(row.charging()).isFalse();
            assertThat(row.openFaultCount()).isEqualTo(2);
            assertThat(row.currentMissionId()).isEqualTo("mission-1");
        });
    }

    // ---------------------------------------------------------------- 일별 KPI

    /**
     * ★ 한쪽 테이블에만 있는 날이 빠지지 않아야 한다.
     *
     * <p>임무 이벤트만 있는 날과 센서 샘플만 있는 날이 따로 존재한다.
     * 한쪽을 기준으로 {@code LEFT JOIN} 하면 반대쪽만 있는 날이 사라져 추세 차트에 구멍이 난다.
     */
    @Test
    @DisplayName("★ activity 만 있는 날과 operations 만 있는 날이 둘 다 나온다")
    void unionsBothDailyTables() {
        jdbc.update("""
                INSERT INTO web_robot_daily_activity
                    (gold_run_id, observed_date, device_id, mission_started_count,
                     mission_completed_count, mission_failed_count, command_sent_count,
                     command_acked_count, command_failed_count, charging_session_count,
                     fault_raised_count, fault_cleared_count, critical_fault_count,
                     emergency_stop_count, mission_success_rate)
                VALUES (?, ?, ?, 3, 2, 0, 40, 39, 1, 1, 0, 0, 0, 0, NULL)
                """, ACTIVE_RUN, DAY, DEVICE);

        jdbc.update("""
                INSERT INTO web_robot_daily_operations
                    (gold_run_id, observed_date, device_id, sample_count, first_sample_at,
                     last_sample_at, gps_sample_count, moving_sample_count,
                     high_acceleration_sample_count, warning_sample_count, critical_sample_count,
                     odometer_delta_m)
                VALUES (?, ?, ?, 600, ?, ?, 600, 480, 0, 0, 0, 1520.5)
                """, ACTIVE_RUN, DAY.plusDays(1), DEVICE,
                LocalDateTime.parse("2026-08-04T00:10:00"),
                LocalDateTime.parse("2026-08-04T10:10:00"));

        List<RobotDailyActivityRow> rows = mapper.robotDailyActivity(
                ACTIVE_RUN, DEVICE, DAY, DAY.plusDays(1));

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).date()).isEqualTo(DAY);
        assertThat(rows.get(0).missionStartedCount()).isEqualTo(3);
        assertThat(rows.get(0).sampleCount()).isNull();
        // ★ 종료 이벤트가 없는 날의 성공률은 null 이다. 0.0 으로 나오면 "전부 실패" 로 읽힌다.
        assertThat(rows.get(0).missionSuccessRate()).isNull();

        assertThat(rows.get(1).date()).isEqualTo(DAY.plusDays(1));
        assertThat(rows.get(1).missionStartedCount()).isNull();
        assertThat(rows.get(1).odometerDeltaM()).isEqualTo(1520.5);
    }

    // ---------------------------------------------------------------- 임무·장애·텔레메트리

    @Test
    @DisplayName("임무는 최근 순 + 상태 필터 + 페이징이 맞물린다")
    void missionsPaged() {
        insertMission("m-1", "2026-08-03T01:00:00", "MISSION_COMPLETED");
        insertMission("m-2", "2026-08-03T02:00:00", "MISSION_FAILED");
        insertMission("m-3", "2026-08-03T03:00:00", "MISSION_COMPLETED");

        assertThat(mapper.countRobotMissions(ACTIVE_RUN, DEVICE, null)).isEqualTo(3);
        assertThat(mapper.countRobotMissions(ACTIVE_RUN, DEVICE, "MISSION_COMPLETED")).isEqualTo(2);

        assertThat(mapper.robotMissions(ACTIVE_RUN, DEVICE, null, 0, 2))
                .extracting("missionId").containsExactly("m-3", "m-2");
        assertThat(mapper.robotMissions(ACTIVE_RUN, DEVICE, null, 2, 2))
                .extracting("missionId").containsExactly("m-1");
    }

    /** 미해제가 위로 올라와야 한다 — 장애 목록을 여는 이유가 대부분 "지금 뭐가 났나" 다. */
    @Test
    @DisplayName("장애는 미해제가 먼저 나오고 openOnly 로 거를 수 있다")
    void faultsOpenFirst() {
        insertFault("f-old", "2026-08-03T09:00:00", "2026-08-03T09:30:00", false);
        insertFault("f-open", "2026-08-03T01:00:00", null, true);

        List<RobotFaultRow> all = mapper.robotFaults(ACTIVE_RUN, DEVICE, false);
        assertThat(all).extracting("faultId").containsExactly("f-open", "f-old");
        assertThat(all.get(0).open()).isTrue();
        assertThat(all.get(0).clearedAt()).isNull();

        assertThat(mapper.robotFaults(ACTIVE_RUN, DEVICE, true))
                .extracting("faultId").containsExactly("f-open");
    }

    /** 반열림 [from, to). 24시간 창을 이어 붙일 때 경계 분이 양쪽에 잡히면 그래프가 겹친다. */
    @Test
    @DisplayName("텔레메트리 기간은 반열림이다")
    void telemetryHalfOpen() {
        insertTelemetry("2026-08-03T00:00:00");
        insertTelemetry("2026-08-03T00:01:00");
        insertTelemetry("2026-08-03T00:02:00");

        List<RobotTelemetryRow> rows = mapper.robotTelemetry(ACTIVE_RUN, DEVICE,
                LocalDateTime.parse("2026-08-03T00:00:00"),
                LocalDateTime.parse("2026-08-03T00:02:00"));

        assertThat(rows).extracting("observedMinute").containsExactly(
                LocalDateTime.parse("2026-08-03T00:00:00"),
                LocalDateTime.parse("2026-08-03T00:01:00"));
    }

    @Test
    @DisplayName("ACTIVE 세대를 찾는다")
    void findsActiveRun() {
        Optional<GoldProjectionRun> run = mapper.findActiveRun();

        assertThat(run).isPresent();
        assertThat(run.get().getGoldRunId()).isEqualTo(ACTIVE_RUN);
    }

    // ---------------------------------------------------------------- fixture

    private Long insertUser() {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO users (provider, provider_id, email, name)
                    VALUES ('GOOGLE', ?, 'gold-it@example.com', 'Gold IT')
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, "gold-it-" + System.nanoTime());
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    private Long insertTeam(Long userId, String name) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO teams (name, created_by) VALUES (?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, name);
            ps.setLong(2, userId);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    private void insertRobot(Long team, String uid, String deviceId, String name) {
        jdbc.update("INSERT INTO robots (team_id, robot_uid, device_id, name) VALUES (?, ?, ?, ?)",
                team, uid, deviceId, name);
    }

    private void insertRun(String runId, String status) {
        jdbc.update("""
                INSERT INTO gold_projection_runs
                    (gold_run_id, schema_version, status, total_rows, generated_at, activated_at)
                VALUES (?, 4, ?, 0, ?, ?)
                """, runId, status,
                LocalDateTime.parse("2026-08-04T01:18:53"),
                LocalDateTime.parse("2026-08-04T01:20:00"));
    }

    private void insertSpeciesRow(String runId, LocalDate date, String deviceId, String species,
                                  String identityStatus, long observations,
                                  double confidenceSum, long confidenceCount) {
        jdbc.update("""
                INSERT INTO web_daily_species_summary
                    (gold_run_id, observed_date, device_id, species, analysis_status, identity_status,
                     observation_count, species_confidence_sum, species_confidence_count,
                     average_species_confidence, identity_similarity_sum, identity_similarity_count,
                     average_identity_similarity, matched_count, new_count, uncertain_count)
                VALUES (?, ?, ?, ?, 'COMPLETED', ?, ?, ?, ?, ?, 0, 0, NULL, 0, ?, 0)
                """, runId, date, deviceId, species, identityStatus, observations,
                confidenceSum, confidenceCount,
                // 저장된 단순 평균. 재집계가 이 값을 쓰지 않는 것을 확인하려고 일부러 채운다.
                confidenceCount == 0 ? null : confidenceSum / confidenceCount,
                observations);
    }

    private void insertGridRow(String runId, LocalDate date, String deviceId, String species,
                               double lat, double lng, long observations, long identified) {
        jdbc.update("""
                INSERT INTO web_daily_species_region_summary
                    (gold_run_id, observed_date, device_id, species, analysis_status, identity_status,
                     latitude_grid, longitude_grid, observation_count, identified_observation_count)
                VALUES (?, ?, ?, ?, 'COMPLETED', 'NEW', ?, ?, ?, ?)
                """, runId, date, deviceId, species, lat, lng, observations, identified);
    }

    private void insertMission(String missionId, String startedAt, String status) {
        jdbc.update("""
                INSERT INTO web_robot_mission_history
                    (gold_run_id, mission_id, device_id, mission_started_at, mission_ended_at,
                     mission_status, mission_type, planned_distance_m, actual_distance_m,
                     duration_seconds)
                VALUES (?, ?, ?, ?, ?, ?, 'PATROL', 1000, 980, 1800)
                """, ACTIVE_RUN, missionId, DEVICE,
                LocalDateTime.parse(startedAt), LocalDateTime.parse(startedAt).plusMinutes(30), status);
    }

    private void insertFault(String faultId, String raisedAt, String clearedAt, boolean open) {
        jdbc.update("""
                INSERT INTO web_robot_fault_history
                    (gold_run_id, fault_id, device_id, raised_at, cleared_at, is_open,
                     duration_minutes, severity, fault_code)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'ERROR', 'BATTERY_LOW')
                """, ACTIVE_RUN, faultId, DEVICE, LocalDateTime.parse(raisedAt),
                clearedAt == null ? null : LocalDateTime.parse(clearedAt),
                open ? 1 : 0, clearedAt == null ? null : 30.0);
    }

    private void insertTelemetry(String minute) {
        jdbc.update("""
                INSERT INTO web_robot_telemetry_minute
                    (gold_run_id, observed_minute, device_id, sample_count, gps_sample_count,
                     moving_sample_count, average_speed_mps, average_battery_percent,
                     warning_sample_count, critical_sample_count)
                VALUES (?, ?, ?, 60, 60, 40, 0.8, 82.5, 0, 0)
                """, ACTIVE_RUN, LocalDateTime.parse(minute), DEVICE);
    }
}
