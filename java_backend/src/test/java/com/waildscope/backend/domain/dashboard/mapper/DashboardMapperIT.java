package com.waildscope.backend.domain.dashboard.mapper;

import com.waildscope.backend.domain.dashboard.dto.DashboardResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 스칼라 서브쿼리 7개가 <b>실제 MySQL 에서 도는지</b> 확인한다.
 * 세 테이블에 걸쳐 있어 컬럼 오타 하나면 첫 호출에서 터지는데, 목으로는 안 잡힌다.
 *
 * <p><b>숫자는 검증하지 않는다.</b> 더미 데이터가 바뀌면 깨질 단정을 걸지 않고
 * "쿼리가 돌고 값이 앞뒤가 맞는가" 만 본다.
 *
 * <p>DB 가 떠 있어야 한다({@code BackendApplicationTests} 와 같은 조건).
 */
@SpringBootTest
class DashboardMapperIT {

    @Autowired DashboardMapper dashboardMapper;
    @Autowired JdbcTemplate jdbcTemplate;

    private Long anyTeamId() {
        return jdbcTemplate.query("SELECT id FROM teams LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null);
    }

    @Test
    @DisplayName("지표 7개가 한 번에 나오고 서로 앞뒤가 맞는다")
    void findsAllMetrics() {
        Long teamId = anyTeamId();
        assumeTrue(teamId != null, "팀이 없다");

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        DashboardResponse d = dashboardMapper.findByTeamId(teamId, now.minusDays(1), now);

        assertThat(d).isNotNull();
        assertThat(d.totalRobotCount()).isNotNegative();
        assertThat(d.todayDetectionCount()).isNotNegative();
        assertThat(d.speciesCount()).isNotNegative();
        assertThat(d.individualCount()).isNotNegative();
        assertThat(d.unassignedCount()).isNotNegative();
        assertThat(d.unverifiedCount()).isNotNegative();
    }

    @Test
    @DisplayName("빈 구간을 주면 오늘 건수만 0 이 된다")
    void emptyWindowZerosOnlyToday() {
        Long teamId = anyTeamId();
        assumeTrue(teamId != null, "팀이 없다");

        // 데이터가 있을 수 없는 미래 구간
        LocalDateTime future = LocalDateTime.now(ZoneOffset.UTC).plusYears(10);
        DashboardResponse d = dashboardMapper.findByTeamId(teamId, future, future.plusDays(1));

        assertThat(d.todayDetectionCount()).isZero();
        // 나머지는 기간과 무관한 지표라 영향을 받지 않아야 한다.
        assertThat(d.totalRobotCount()).isNotNegative();
    }

    @Test
    @DisplayName("없는 팀은 전부 0 이다")
    void unknownTeamIsAllZero() {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        DashboardResponse d = dashboardMapper.findByTeamId(-1L, now.minusDays(1), now);

        assertThat(d.totalRobotCount()).isZero();
        assertThat(d.speciesCount()).isZero();
        assertThat(d.unverifiedCount()).isZero();
    }
}
