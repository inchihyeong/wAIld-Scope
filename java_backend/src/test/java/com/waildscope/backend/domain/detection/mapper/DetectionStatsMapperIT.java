package com.waildscope.backend.domain.detection.mapper;

import com.waildscope.backend.domain.detection.dto.SpeciesStatsResponse;
import com.waildscope.backend.domain.detection.dto.StatsPeriod;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * 통계 SQL 이 <b>실제 MySQL 에서 도는지</b> 확인한다. 단위 테스트로는 대신할 수 없다 —
 * 매퍼를 목으로 세우면 {@code CONVERT_TZ} 도 {@code SUM(... IN ...)} 도 검증되지 않고,
 * XML 파싱만 통과한 채 첫 호출에서 터진다.
 *
 * <p><b>숫자는 검증하지 않는다.</b> 더미 데이터가 바뀌면 깨질 단정을 걸지 않고,
 * "쿼리가 돌고 값의 모양이 맞는가" 만 본다.
 *
 * <p>DB 가 떠 있어야 한다({@code BackendApplicationTests} 와 같은 조건).
 */
@SpringBootTest
class DetectionStatsMapperIT {

    /** seed_detections.sql 의 대상 팀. 없으면 각 테스트가 건너뛴다. */
    private static final Long TEAM_ID = 4L;

    @Autowired DetectionStatsMapper detectionStatsMapper;

    private static StatsPeriod recentYear(String species) {
        LocalDateTime to = LocalDateTime.now(ZoneOffset.UTC);
        return StatsPeriod.of(TEAM_ID, to.minusDays(365), to, null, species);
    }

    @Test
    @DisplayName("aggregate 가 실행되고 0건이어도 avgConfidence 가 null 이 아니다")
    void aggregateRuns() {
        DetectionStatsMapper.Aggregate aggregate = detectionStatsMapper.aggregate(recentYear(null));

        assertThat(aggregate).isNotNull();
        assertThat(aggregate.detectionCount()).isNotNegative();
        // 0건이면 AVG 가 NULL 인데 계약상 null 이 아니어야 한다. SQL 의 COALESCE 가 이걸 지킨다.
        assertThat(aggregate.avgConfidence()).isNotNull();
        assertThat(aggregate.verifiedCount()).isBetween(0L, aggregate.detectionCount());
    }

    @Test
    @DisplayName("countBy 가 직전 기간에도 실행된다")
    void countByRunsForPreviousPeriod() {
        assertThat(detectionStatsMapper.countBy(recentYear(null).previous())).isNotNegative();
    }

    @Test
    @DisplayName("종 분포가 건수 내림차순으로 나온다")
    void speciesDistributionIsSortedDesc() {
        List<SpeciesStatsResponse.SpeciesCount> rows =
                detectionStatsMapper.speciesDistribution(recentYear(null));
        assumeFalse(rows.isEmpty(), "감지 데이터가 없다 (seed_detections.sql 참고)");

        assertThat(rows).isSortedAccordingTo(
                (a, b) -> Long.compare(b.count(), a.count()));
        assertThat(rows).allSatisfy(row -> assertThat(row.species()).isNotBlank());
    }

    /**
     * ★ 이게 이 파일의 핵심이다. {@code CONVERT_TZ} 에 존 이름을 넘기면
     * {@code mysql.time_zone_*} 이 없는 환경에서 <b>에러가 아니라 조용히 NULL</b> 이 된다.
     * 고정 오프셋을 쓰는 이유가 그건데, 실제로 NULL 이 아닌지는 DB 에 물어봐야 안다.
     */
    @Test
    @DisplayName("일자 버킷이 NULL 로 나오지 않는다 — CONVERT_TZ 함정")
    void dailyBucketsAreNotNull() {
        List<DetectionStatsMapper.DailyCount> rows =
                detectionStatsMapper.dailyCounts(recentYear(null));
        assumeFalse(rows.isEmpty(), "감지 데이터가 없다 (seed_detections.sql 참고)");

        assertThat(rows).allSatisfy(row -> {
            assertThat(row.date()).isNotNull();
            assertThat(row.count()).isPositive();
        });
    }

    @Test
    @DisplayName("시간 버킷이 0~23 범위다")
    void hourlyBucketsAreInRange() {
        List<DetectionStatsMapper.HourCount> rows =
                detectionStatsMapper.hourlyCounts(recentYear(null));
        assumeFalse(rows.isEmpty(), "감지 데이터가 없다 (seed_detections.sql 참고)");

        assertThat(rows).allSatisfy(row -> assertThat(row.hour()).isBetween(0, 23));
    }

    @Test
    @DisplayName("종 필터가 걸린 조건도 실행된다")
    void speciesFilterRuns() {
        assertThat(detectionStatsMapper.hourlyCounts(recentYear("water_deer"))).isNotNull();
    }
}
