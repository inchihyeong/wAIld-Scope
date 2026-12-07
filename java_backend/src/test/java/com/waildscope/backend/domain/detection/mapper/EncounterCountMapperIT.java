package com.waildscope.backend.domain.detection.mapper;

import com.waildscope.backend.domain.dashboard.mapper.DashboardMapper;
import com.waildscope.backend.domain.detection.dto.HeatmapResponse;
import com.waildscope.backend.domain.detection.dto.HeatmapSearchCondition;
import com.waildscope.backend.domain.detection.dto.SpeciesStatsResponse;
import com.waildscope.backend.domain.detection.dto.StatsPeriod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ★ <b>관측 횟수가 트랙 수와 다르게 세어지는지</b>를 실제 MySQL 로 확인한다.
 *
 * <p>이게 이 기능의 전부다. 엣지 YOLO 트래커가 한 마리를 여러 트랙으로 쪼개고 계약이
 * 1트랙 = 1메시지라, {@code COUNT(*)} 로 세면 관측 수가 그대로 부풀려진다
 * (Core AI 실측 2.24배). 같은 방문의 트랙은 같은 {@code encounter_id} 를 달고 온다.
 *
 * <p><b>단위 테스트로는 대신할 수 없다.</b> 매퍼를 목으로 세우면
 * {@code COUNT(DISTINCT COALESCE(...))} 가 실제로 무엇을 세는지 검증되지 않는다 —
 * 특히 {@code COUNT(DISTINCT x)} 가 <b>NULL 을 통째로 무시</b>하는 성질은
 * DB 에 물어보지 않으면 알 수 없고, 틀리면 예외가 아니라 <b>화면이 0</b> 이 된다.
 *
 * <p><b>쓰기는 전부 롤백된다</b> ({@code @Transactional}). 로컬 더미 데이터를 안 건드린다.
 *
 * <p>DB 가 떠 있어야 한다({@code BackendApplicationTests} 와 같은 조건).
 */
@SpringBootTest
@Transactional
class EncounterCountMapperIT {

    /**
     * 더미 데이터와 겹치지 않는 시각. 여기에만 행을 넣고 이 구간만 집계해
     * 시드 데이터 양에 상관없이 <b>정확한 숫자</b>를 단정할 수 있게 한다.
     */
    private static final LocalDateTime AT = LocalDateTime.parse("2019-03-07T04:00:00");
    private static final LocalDateTime FROM = AT.minusHours(1);
    private static final LocalDateTime TO = AT.plusHours(1);

    private static final String SPECIES = "leopard_cat";

    @Autowired DetectionStatsMapper detectionStatsMapper;
    @Autowired DetectionMapper detectionMapper;
    @Autowired DashboardMapper dashboardMapper;
    @Autowired JdbcTemplate jdbcTemplate;

    private Long teamId;
    private Long robotId;

    @BeforeEach
    void findRobot() {
        // 로봇이 있어야 팀도 정해진다. detections 는 두 컬럼 다 NOT NULL 이다.
        jdbcTemplate.query("SELECT id, team_id FROM robots WHERE deleted_at IS NULL LIMIT 1", rs -> {
            robotId = rs.getLong("id");
            teamId = rs.getLong("team_id");
        });
        assumeTrue(robotId != null, "로봇이 없다 - 팀·로봇 시드가 필요하다");
    }

    /** 트랙 1건. {@code encounterId} 가 null 이면 그 행은 방문 정보가 없는 옛 데이터를 흉내낸다. */
    private void insertTrack(String eventId, String encounterId) {
        jdbcTemplate.update("""
                INSERT INTO detections
                    (source_event_id, encounter_id, team_id, robot_id,
                     species, confidence, lat, lng, location,
                     detected_at, verification_status)
                VALUES (?, ?, ?, ?, ?, 0.9000, 35.3368670, 127.7318100,
                        ST_SRID(POINT(127.7318100, 35.3368670), 4326), ?, 'UNVERIFIED')
                """, eventId, encounterId, teamId, robotId, SPECIES, AT);
    }

    private StatsPeriod period() {
        return StatsPeriod.of(teamId, FROM, TO, null, null);
    }

    /**
     * 한 마리가 한 번 지나가며 트랙 3개로 잘린 상황. 이게 실제로 일어나는 일이고,
     * 여기서 3이 나오면 화면의 모든 숫자가 부풀려진다.
     */
    @Test
    @DisplayName("같은 encounterId 의 트랙 3건은 관측 1회로 센다")
    void countsOneEncounterOnce() {
        insertTrack("it-enc-1", "enc-A");
        insertTrack("it-enc-2", "enc-A");
        insertTrack("it-enc-3", "enc-A");

        DetectionStatsMapper.Aggregate aggregate = detectionStatsMapper.aggregate(period());

        assertThat(aggregate.detectionCount()).isEqualTo(1);
        // 트랙 수는 원본 그대로여야 파편화 배율(3.0)을 진단할 수 있다.
        assertThat(aggregate.trackCount()).isEqualTo(3);
    }

    /**
     * ★ 가장 위험한 자리. {@code COUNT(DISTINCT x)} 는 NULL 을 통째로 무시한다.
     * {@code COALESCE(encounter_id, id)} 가 없으면 이 값이 <b>0</b> 이 되고,
     * 컬럼이 생기기 전에 쌓인 데이터와 Core AI 배포 전 데이터가 화면에서 전부 사라진다.
     */
    @Test
    @DisplayName("encounterId 가 NULL 인 옛 행도 각각 1건으로 센다")
    void countsNullEncounterAsOwnObservation() {
        insertTrack("it-null-1", null);
        insertTrack("it-null-2", null);

        DetectionStatsMapper.Aggregate aggregate = detectionStatsMapper.aggregate(period());

        assertThat(aggregate.detectionCount()).isEqualTo(2);
        assertThat(aggregate.trackCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("방문 있는 것과 NULL 이 섞여도 각각의 규칙으로 센다")
    void countsMixedRows() {
        insertTrack("it-mix-1", "enc-A");
        insertTrack("it-mix-2", "enc-A");
        insertTrack("it-mix-3", "enc-B");
        insertTrack("it-mix-4", null);

        DetectionStatsMapper.Aggregate aggregate = detectionStatsMapper.aggregate(period());

        // enc-A(1) + enc-B(1) + NULL 행(1) = 3
        assertThat(aggregate.detectionCount()).isEqualTo(3);
        assertThat(aggregate.trackCount()).isEqualTo(4);
    }

    /** 증감률의 비교군이라 aggregate 와 단위가 어긋나면 증감률이 통째로 거짓말이 된다. */
    @Test
    @DisplayName("countBy 도 aggregate 와 같은 단위로 센다")
    void countByMatchesAggregate() {
        insertTrack("it-cnt-1", "enc-A");
        insertTrack("it-cnt-2", "enc-A");

        assertThat(detectionStatsMapper.countBy(period()))
                .isEqualTo(detectionStatsMapper.aggregate(period()).detectionCount())
                .isEqualTo(1);
    }

    @Test
    @DisplayName("종별 분포도 관측 단위로 센다")
    void speciesDistributionCountsObservations() {
        insertTrack("it-sp-1", "enc-A");
        insertTrack("it-sp-2", "enc-A");
        insertTrack("it-sp-3", "enc-B");

        List<SpeciesStatsResponse.SpeciesCount> rows =
                detectionStatsMapper.speciesDistribution(period());

        assertThat(rows).singleElement()
                .satisfies(row -> {
                    assertThat(row.species()).isEqualTo(SPECIES);
                    assertThat(row.count()).isEqualTo(2);
                });
    }

    @Test
    @DisplayName("일별·시간대 버킷도 관측 단위로 센다")
    void timeBucketsCountObservations() {
        insertTrack("it-tm-1", "enc-A");
        insertTrack("it-tm-2", "enc-A");
        insertTrack("it-tm-3", "enc-B");

        assertThat(detectionStatsMapper.dailyCounts(period()))
                .singleElement()
                .satisfies(row -> assertThat(row.count()).isEqualTo(2));
        assertThat(detectionStatsMapper.hourlyCounts(period()))
                .singleElement()
                .satisfies(row -> assertThat(row.count()).isEqualTo(2));
    }

    /**
     * 밀도를 트랙 수로 그리면 트래커가 자주 끊긴 지점이 동물이 많이 나온 곳처럼
     * 붉게 보인다. 사실이 아닌 지도가 나간다.
     */
    @Test
    @DisplayName("히트맵 셀도 관측 단위로 센다")
    void heatmapCountsObservations() {
        insertTrack("it-hm-1", "enc-A");
        insertTrack("it-hm-2", "enc-A");
        insertTrack("it-hm-3", "enc-B");

        HeatmapSearchCondition condition = HeatmapSearchCondition.of(
                teamId,
                new BigDecimal("35.0"), new BigDecimal("35.9"),
                new BigDecimal("127.0"), new BigDecimal("127.9"),
                FROM, TO, null, 4);

        long total = detectionMapper.findHeatmapCells(condition).stream()
                .mapToLong(HeatmapResponse.Cell::count).sum();

        assertThat(total).isEqualTo(2);
    }

    /**
     * 대시보드는 두 단위를 <b>한 응답 안에</b> 섞어 담는다. 한 번의 호출로 둘 다 확인한다:
     * 오늘 탐지는 관측 단위(트랙 3개 → 1), 미검수는 행 단위(→ 3)다.
     *
     * <p>검수 큐를 DISTINCT 로 묶으면 사람이 눌러야 할 항목이 실제보다 적게 보인다 —
     * 트랙 3개면 3번 눌러야 하기 때문이다.
     *
     * <p>⚠️ 매퍼를 <b>한 번만</b> 부른다. MyBatis 1차 캐시는 SqlSession 단위라
     * 같은 트랜잭션에서 같은 파라미터로 다시 부르면 <b>DB 를 안 가고 캐시가 나온다</b> —
     * before/after 로 짜면 항상 차이가 0 이라 통과처럼 보인다(실제로 여기서 한 번 밟았다).
     * 기준값은 MyBatis 를 안 타는 JdbcTemplate 으로 따로 잰다.
     */
    @Test
    @DisplayName("대시보드는 오늘 탐지는 관측 단위, 미검수는 행 단위로 센다")
    void dashboardMixesObservationAndRowUnits() {
        long unverifiedBefore = countUnverified();

        insertTrack("it-db-1", "enc-A");
        insertTrack("it-db-2", "enc-A");
        insertTrack("it-db-3", "enc-A");

        var dashboard = dashboardMapper.findByTeamId(teamId, FROM, TO);

        // 트랙 3개지만 한 마리가 한 번 온 것이다.
        assertThat(dashboard.todayDetectionCount()).isEqualTo(1);
        assertThat(dashboard.unverifiedCount() - unverifiedBefore).isEqualTo(3);
    }

    private long countUnverified() {
        Long count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM detections
                WHERE team_id = ? AND verification_status = 'UNVERIFIED'
                """, Long.class, teamId);
        return count == null ? 0 : count;
    }
}
