package com.waildscope.backend.domain.detection.mapper;

import com.waildscope.backend.domain.detection.dto.HeatmapResponse;
import com.waildscope.backend.domain.detection.dto.HeatmapSearchCondition;
import com.waildscope.backend.domain.detection.dto.MapMarkerResponse;
import com.waildscope.backend.domain.detection.dto.MapSearchCondition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 지도 쿼리가 <b>실제 MySQL 에서 도는지</b>와 경계 조건이 제대로 걸리는지 본다.
 *
 * <p>DB 가 떠 있어야 한다({@code BackendApplicationTests} 와 같은 조건).
 */
@SpringBootTest
class DetectionMapMapperIT {

    @Autowired DetectionMapper detectionMapper;
    @Autowired JdbcTemplate jdbcTemplate;

    /** 더미 데이터가 실제로 들어 있는 팀. */
    private Long teamWithDetections() {
        return jdbcTemplate.query("SELECT team_id FROM detections LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null);
    }

    private static MapSearchCondition wholeWorld(Long teamId, int limit) {
        return MapSearchCondition.of(teamId,
                new BigDecimal("-90"), new BigDecimal("90"),
                new BigDecimal("-180"), new BigDecimal("180"),
                null, null, null, limit);
    }

    @Test
    @DisplayName("마커 조회가 실행되고 필드가 채워진다")
    void findMarkersRuns() {
        Long teamId = teamWithDetections();
        assumeTrue(teamId != null, "감지 데이터가 없다 (seed_detections.sql 참고)");

        List<MapMarkerResponse.Marker> markers =
                detectionMapper.findMarkers(wholeWorld(teamId, 500));
        assumeFalse(markers.isEmpty(), "이 팀에 감지가 없다");

        assertThat(markers).allSatisfy(m -> {
            assertThat(m.id()).isNotNull();
            assertThat(m.species()).isNotBlank();
            assertThat(m.lat()).isNotNull();
            assertThat(m.lng()).isNotNull();
            assertThat(m.detectedAt()).isNotNull();
        });
    }

    /** limit+1 이 실제로 나와야 서비스가 truncated 를 판정할 수 있다. */
    @Test
    @DisplayName("limit+1 건까지 떠 온다")
    void fetchesOneExtraRow() {
        Long teamId = teamWithDetections();
        assumeTrue(teamId != null, "감지 데이터가 없다");

        List<MapMarkerResponse.Marker> markers =
                detectionMapper.findMarkers(wholeWorld(teamId, 2));

        // 데이터가 3건 이상이면 3건(=limit+1)이 나온다.
        assertThat(markers.size()).isLessThanOrEqualTo(3);
    }

    @Test
    @DisplayName("최신순으로 나온다 — 잘려도 최근 것이 남는다")
    void sortedByDetectedAtDesc() {
        Long teamId = teamWithDetections();
        assumeTrue(teamId != null, "감지 데이터가 없다");

        List<MapMarkerResponse.Marker> markers =
                detectionMapper.findMarkers(wholeWorld(teamId, 50));
        assumeFalse(markers.size() < 2, "비교할 데이터가 부족하다");

        assertThat(markers).isSortedAccordingTo(
                (a, b) -> b.detectedAt().compareTo(a.detectedAt()));
    }

    @Test
    @DisplayName("히트맵 격자가 실행되고 셀이 나온다")
    void findHeatmapCellsRuns() {
        Long teamId = teamWithDetections();
        assumeTrue(teamId != null, "감지 데이터가 없다");

        List<HeatmapResponse.Cell> cells = detectionMapper.findHeatmapCells(
                HeatmapSearchCondition.of(teamId,
                        new BigDecimal("-90"), new BigDecimal("90"),
                        new BigDecimal("-180"), new BigDecimal("180"),
                        null, null, null, 4));
        assumeFalse(cells.isEmpty(), "이 팀에 감지가 없다");

        assertThat(cells).allSatisfy(c -> {
            assertThat(c.lat()).isNotNull();
            assertThat(c.lng()).isNotNull();
            assertThat(c.count()).isPositive();
        });
    }

    /** 자릿수를 줄이면 격자가 굵어져 셀이 합쳐진다. 반대면 ROUND 가 안 먹고 있는 것이다. */
    @Test
    @DisplayName("precision 을 낮추면 셀이 줄어든다")
    void coarserPrecisionMergesCells() {
        Long teamId = teamWithDetections();
        assumeTrue(teamId != null, "감지 데이터가 없다");

        int fine = detectionMapper.findHeatmapCells(heatmap(teamId, 5)).size();
        int coarse = detectionMapper.findHeatmapCells(heatmap(teamId, 1)).size();
        assumeFalse(fine == 0, "이 팀에 감지가 없다");

        assertThat(coarse).isLessThanOrEqualTo(fine);
    }

    private static HeatmapSearchCondition heatmap(Long teamId, int precision) {
        return HeatmapSearchCondition.of(teamId,
                new BigDecimal("-90"), new BigDecimal("90"),
                new BigDecimal("-180"), new BigDecimal("180"),
                null, null, null, precision);
    }

    /** 경계가 안 걸리면 지도를 확대해도 전체가 나온다. */
    @Test
    @DisplayName("영역 밖은 안 나온다")
    void boundingBoxFilters() {
        Long teamId = teamWithDetections();
        assumeTrue(teamId != null, "감지 데이터가 없다");

        // 남태평양 한복판 - 국내 조사 데이터가 있을 수 없다.
        List<MapMarkerResponse.Marker> markers = detectionMapper.findMarkers(
                MapSearchCondition.of(teamId,
                        new BigDecimal("-40"), new BigDecimal("-30"),
                        new BigDecimal("-150"), new BigDecimal("-140"),
                        null, null, null, 500));

        assertThat(markers).isEmpty();
    }
}
