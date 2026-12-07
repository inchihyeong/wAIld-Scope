package com.waildscope.backend.domain.detection.mapper;

import com.waildscope.backend.domain.detection.dto.DetectionExportRow;
import com.waildscope.backend.domain.detection.dto.StatsPeriod;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * CSV 쿼리가 <b>실제 MySQL 에서 도는지</b> 본다. 조인 셋(로봇·종·개체)과
 * {@code CONVERT_TZ} + {@code DATE_FORMAT}, 그리고 스트리밍 경로가 한꺼번에 걸린다.
 *
 * <p>{@code @Transactional} 이 있어야 스트리밍 결과셋이 커넥션을 붙잡고 읽어 나갈 수 있다 —
 * 운영 코드({@code DetectionExportService})가 같은 이유로 트랜잭션을 건다.
 *
 * <p>DB 가 떠 있어야 한다({@code BackendApplicationTests} 와 같은 조건).
 */
@SpringBootTest
@Transactional(readOnly = true)
class DetectionExportMapperIT {

    @Autowired DetectionMapper detectionMapper;
    @Autowired JdbcTemplate jdbcTemplate;

    private Long teamWithDetections() {
        return jdbcTemplate.query("SELECT team_id FROM detections LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null);
    }

    private static StatsPeriod wholePeriod(Long teamId) {
        LocalDateTime to = LocalDateTime.now(ZoneOffset.UTC);
        return StatsPeriod.of(teamId, to.minusDays(365), to, null, null);
    }

    @Test
    @DisplayName("건수 세기가 실행된다")
    void countRuns() {
        Long teamId = teamWithDetections();
        assumeTrue(teamId != null, "감지 데이터가 없다 (seed_detections.sql 참고)");

        assertThat(detectionMapper.countForExport(wholePeriod(teamId))).isNotNegative();
    }

    @Test
    @DisplayName("스트리밍이 한 행씩 넘어오고 필드가 채워진다")
    void streamsRows() {
        Long teamId = teamWithDetections();
        assumeTrue(teamId != null, "감지 데이터가 없다");

        List<DetectionExportRow> rows = new ArrayList<>();
        detectionMapper.streamForExport(wholePeriod(teamId),
                ctx -> rows.add(ctx.getResultObject()));
        assumeFalse(rows.isEmpty(), "이 기간에 감지가 없다");

        assertThat(rows).allSatisfy(r -> {
            assertThat(r.id()).isNotNull();
            assertThat(r.robotName()).isNotBlank();
            assertThat(r.species()).isNotBlank();
            // 마스터에 없는 종이면 코드로 폴백하므로 어느 쪽이든 비어 있으면 안 된다.
            assertThat(r.nameKo()).isNotBlank();
            assertThat(r.lat()).isNotNull();
            assertThat(r.lng()).isNotNull();
        });
    }

    /**
     * ★ 여기가 핵심이다. UTC 로 내보내면 연구자가 엑셀에서 매번 9시간을 더해야 하고,
     * 존 이름을 넘겼다면 {@code mysql.time_zone_*} 이 없는 환경에서 조용히 NULL 이 된다.
     */
    @Test
    @DisplayName("detectedAt 이 KST 로 변환된 문자열이다")
    void detectedAtIsLocalisedString() {
        Long teamId = teamWithDetections();
        assumeTrue(teamId != null, "감지 데이터가 없다");

        List<DetectionExportRow> rows = new ArrayList<>();
        detectionMapper.streamForExport(wholePeriod(teamId),
                ctx -> rows.add(ctx.getResultObject()));
        assumeFalse(rows.isEmpty(), "이 기간에 감지가 없다");

        assertThat(rows).allSatisfy(r ->
                assertThat(r.detectedAt())
                        .as("NULL 이면 CONVERT_TZ 가 조용히 실패한 것이다")
                        .isNotNull()
                        .matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}"));

        // UTC 원본과 9시간 차이인지 한 건만 대조한다.
        DetectionExportRow first = rows.get(0);
        String utc = jdbcTemplate.queryForObject(
                "SELECT DATE_FORMAT(detected_at, '%Y-%m-%d %H:%i:%s') FROM detections WHERE id = ?",
                String.class, first.id());
        assertThat(java.time.LocalDateTime.parse(first.detectedAt().replace(' ', 'T')))
                .isEqualTo(java.time.LocalDateTime.parse(utc.replace(' ', 'T')).plusHours(9));
    }
}
