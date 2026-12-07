package com.waildscope.backend.domain.team.mapper;

import com.waildscope.backend.domain.team.vo.TeamRole;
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
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 팀 삭제를 <b>실제 MySQL 로</b> 확인한다.
 *
 * <p>여기서 검증하는 것이 전부 SQL 쪽이라 단위 테스트로는 대신할 수 없다:
 * <ul>
 *   <li>★★ <b>{@code findRole} 이 소프트 삭제된 팀을 거르는가</b> — 이게 실제 차단 지점이다.
 *       조인이 없으면 팀을 지워도 {@code team_members} 행이 남아 롤이 계속 나오고,
 *       <b>목록에서만 사라진 채 팀 API 가 전부 그대로 동작한다</b></li>
 *   <li>{@code softDelete} 가 {@code join_code} 를 비우는가 (UNIQUE 공간 점유 해제)</li>
 *   <li>{@code countActiveRobots} 가 소프트 삭제된 로봇을 빼는가</li>
 * </ul>
 *
 * <p><b>쓰기는 전부 롤백된다</b> ({@code @Transactional}).
 */
@SpringBootTest
@Transactional
class TeamMapperIT {

    @Autowired TeamMapper teamMapper;
    @Autowired TeamMemberMapper teamMemberMapper;
    @Autowired JdbcTemplate jdbc;

    private Long userId;
    private Long teamId;

    @BeforeEach
    void setUp() {
        userId = insertUser();
        teamId = insertTeam(userId, "IT 삭제테스트팀", "IT-CODE-" + (System.nanoTime() % 100_000));
        insertMember(teamId, userId, TeamRole.OWNER);
    }

    /**
     * ★★ 이 테스트가 이 파일의 이유다.
     *
     * <p>{@code findRole} 이 곧 {@code TeamService.requireMember} 이고, 그게 다시 팀 관련
     * 모든 요청의 관문이다. 소프트 삭제를 걸러 주지 않으면 지운 팀의 감지·로봇·통계·Gold 가
     * 전부 그대로 조회된다.
     */
    @Test
    @DisplayName("★ 팀을 지우면 소속 판정에서 빠진다 (팀 API 전체가 막힌다)")
    void softDeleteRevokesMembership() {
        assertThat(teamMemberMapper.findRole(teamId, userId)).contains(TeamRole.OWNER);

        teamMapper.softDelete(teamId);

        // team_members 행은 그대로 남아 있지만 소속으로 인정되지 않아야 한다
        assertThat(rowsInTeamMembers()).isEqualTo(1);
        assertThat(teamMemberMapper.findRole(teamId, userId)).isEmpty();
    }

    @Test
    @DisplayName("지운 팀은 내 팀 목록에서 사라진다")
    void softDeleteRemovesFromList() {
        assertThat(teamMapper.findSummariesByUserId(userId))
                .extracting("id").contains(teamId);

        teamMapper.softDelete(teamId);

        assertThat(teamMapper.findSummariesByUserId(userId))
                .extracting("id").doesNotContain(teamId);
    }

    /**
     * {@code join_code} 는 UNIQUE 라 지운 팀이 붙들고 있으면 그 문자열이 영영 재사용되지 않는다.
     * 조회는 이미 삭제된 팀을 거르므로 동작 차이는 없고, 죽은 코드가 쌓이는 것만 막는다.
     */
    @Test
    @DisplayName("팀을 지우면 초대 코드가 비워져 그 코드로 가입할 수 없다")
    void softDeleteClearsJoinCode() {
        String code = jdbc.queryForObject(
                "SELECT join_code FROM teams WHERE id = ?", String.class, teamId);
        assertThat(teamMapper.findByJoinCode(code)).isPresent();

        teamMapper.softDelete(teamId);

        assertThat(teamMapper.findByJoinCode(code)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT join_code FROM teams WHERE id = ?",
                String.class, teamId)).isNull();
    }

    /** 두 번 눌러도 안전해야 한다. 두 번째는 0행이라 서비스가 "이미 지워졌다" 를 알 수 있다. */
    @Test
    @DisplayName("두 번 삭제하면 두 번째는 0행이다")
    void softDeleteIsIdempotent() {
        assertThat(teamMapper.softDelete(teamId)).isEqualTo(1);
        assertThat(teamMapper.softDelete(teamId)).isZero();
    }

    /*
     * ⚠️ 아래 세 테스트가 countActiveRobots 를 각각 "한 번씩만" 부르는 데는 이유가 있다.
     *
     *   MyBatis 1차 캐시는 SqlSession 범위이고, @Transactional 이면 트랜잭션 하나가
     *   세션 하나다. 같은 쿼리를 같은 파라미터로 다시 부르면 DB 에 가지 않고 캐시가 답한다.
     *   MyBatis 를 통한 UPDATE 는 그 캐시를 비우지만 JdbcTemplate 으로 넣은 행은
     *   MyBatis 가 모르므로 비우지 않는다.
     *
     *   실제로 한 테스트 안에서 "0 확인 -> 2대 INSERT -> 2 기대" 로 짰다가 0 이 나왔다.
     *   프로덕션 코드가 아니라 테스트가 틀린 것이었지만, 조회 사이에 JdbcTemplate 으로
     *   데이터를 바꾸는 IT 를 쓸 때 언제든 다시 밟는 자리다.
     */

    @Test
    @DisplayName("로봇이 없으면 0이다")
    void countActiveRobotsIsZeroWhenNone() {
        assertThat(teamMapper.countActiveRobots(teamId)).isZero();
    }

    @Test
    @DisplayName("살아 있는 로봇을 센다")
    void countActiveRobotsCountsAlive() {
        insertRobot(teamId, "it-del-001", "IT-DEL-CAM-01");
        insertRobot(teamId, "it-del-002", "IT-DEL-CAM-02");

        assertThat(teamMapper.countActiveRobots(teamId)).isEqualTo(2);
    }

    @Test
    @DisplayName("소프트 삭제된 로봇은 세지 않는다")
    void countActiveRobotsExcludesDeleted() {
        insertRobot(teamId, "it-del-001", "IT-DEL-CAM-01");
        insertRobot(teamId, "it-del-002", "IT-DEL-CAM-02");
        jdbc.update("UPDATE robots SET deleted_at = NOW() WHERE robot_uid = 'it-del-001'");

        assertThat(teamMapper.countActiveRobots(teamId)).isEqualTo(1);
    }

    /** 다른 팀 소속은 이 변경에 영향을 받지 않아야 한다 — 조인이 과하게 걸리면 여기서 걸린다. */
    @Test
    @DisplayName("다른 팀의 소속 판정은 그대로다")
    void otherTeamUnaffected() {
        Long otherTeamId = insertTeam(userId, "IT 남은팀", null);
        insertMember(otherTeamId, userId, TeamRole.MEMBER);

        teamMapper.softDelete(teamId);

        assertThat(teamMemberMapper.findRole(otherTeamId, userId)).contains(TeamRole.MEMBER);
    }

    // ---------------------------------------------------------------- fixture

    private int rowsInTeamMembers() {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM team_members WHERE team_id = ?", Integer.class, teamId);
        return count == null ? 0 : count;
    }

    private Long insertUser() {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO users (provider, provider_id, email, name)
                    VALUES ('GOOGLE', ?, 'team-it@example.com', 'Team IT')
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, "team-it-" + System.nanoTime());
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    private Long insertTeam(Long createdBy, String name, String joinCode) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO teams (name, created_by, join_code) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, name);
            ps.setLong(2, createdBy);
            ps.setString(3, joinCode);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    private void insertMember(Long team, Long user, TeamRole role) {
        // owner_team_id 는 generated column 이라 넣지 않는다
        jdbc.update("INSERT INTO team_members (team_id, user_id, role) VALUES (?, ?, ?)",
                team, user, role.name());
    }

    private void insertRobot(Long team, String uid, String deviceId) {
        jdbc.update("INSERT INTO robots (team_id, robot_uid, device_id, name) VALUES (?, ?, ?, ?)",
                team, uid, deviceId, uid);
    }
}
