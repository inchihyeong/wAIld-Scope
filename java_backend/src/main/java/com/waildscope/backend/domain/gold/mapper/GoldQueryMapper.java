package com.waildscope.backend.domain.gold.mapper;

import com.waildscope.backend.domain.gold.dto.RobotDailyActivityRow;
import com.waildscope.backend.domain.gold.dto.RobotFaultRow;
import com.waildscope.backend.domain.gold.dto.RobotMissionRow;
import com.waildscope.backend.domain.gold.dto.RobotStatusRow;
import com.waildscope.backend.domain.gold.dto.RobotTelemetryRow;
import com.waildscope.backend.domain.gold.dto.SpeciesGridRow;
import com.waildscope.backend.domain.gold.dto.SpeciesSummaryRow;
import com.waildscope.backend.domain.gold.vo.GoldProjectionRun;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Gold projection 조회. 적재({@link GoldSnapshotMapper})와 파일을 나눈 이유는 방향이 반대이기
 * 때문이다 — 저긴 {@code ${}} 로 테이블을 갈아 끼우는 쓰기 전용이고 여긴 화면이 읽는 쿼리다.
 *
 * <h2>★ 모든 쿼리가 {@code runId} 를 받는다</h2>
 * {@code web_*} 행은 세대({@code gold_run_id})별로 겹쳐 쌓이므로, 조건을 빠뜨리면
 * <b>옛 스냅샷과 새 스냅샷이 더해져 숫자가 두 배가 된다.</b> 적재 도중인 {@code LOADING} 세대까지
 * 섞이면 <b>반쯤 들어온 데이터가 화면에 나간다.</b>
 *
 * <p>{@code runId} 가 {@code null} 이면(=아직 {@code ACTIVE} 스냅샷 없음) {@code = NULL} 이 참이 되지
 * 않아 자연히 0행이다. 서비스에서 따로 분기하지 않는 이유가 이것이다.
 *
 * <h2>★ 팀 격리는 {@code robots} 조인으로 한다</h2>
 * Gold 는 {@code device_id} 만 들고 오고 팀을 모른다. {@code JOIN robots} 가 <b>권한 경계</b>라
 * 빠뜨리면 <b>남의 팀 로봇 데이터가 그대로 나간다.</b> 소프트 삭제된 로봇도 같이 제외한다.
 */
@Mapper
public interface GoldQueryMapper {

    /**
     * 지금 조회에 쓸 세대. 없으면 {@code Optional.empty()} 다.
     *
     * <p>이론상 {@code ACTIVE} 는 항상 0~1개다({@code supersedeOthers} 가 보장). 그래도
     * {@code ORDER BY} + {@code LIMIT 1} 을 두는 이유는, 어긋났을 때 예외로 터지는 것보다
     * <b>최신 것을 보여주고 넘어가는 쪽</b>이 화면에 덜 해롭기 때문이다.
     */
    Optional<GoldProjectionRun> findActiveRun();

    /**
     * 종별/일별/장치별 관측 지표.
     *
     * @param groupBy {@code DATE}·{@code SPECIES}·{@code DEVICE} 중 하나.
     *                <b>이 문자열이 XML {@code <choose>} 로 {@code GROUP BY} 컬럼을 고른다</b> —
     *                enum({@code SpeciesSummaryGroupBy})을 거친 값만 들어온다
     */
    List<SpeciesSummaryRow> speciesSummary(@Param("runId") String runId,
                                           @Param("teamId") Long teamId,
                                           @Param("from") LocalDate from,
                                           @Param("to") LocalDate to,
                                           @Param("species") String species,
                                           @Param("deviceId") String deviceId,
                                           @Param("groupBy") String groupBy);

    /** GPS 0.01도 격자 밀도. 기간·장치·개체식별 상태를 가로질러 합친다. */
    List<SpeciesGridRow> speciesGrid(@Param("runId") String runId,
                                     @Param("teamId") Long teamId,
                                     @Param("from") LocalDate from,
                                     @Param("to") LocalDate to,
                                     @Param("species") String species,
                                     @Param("deviceId") String deviceId);

    /**
     * 팀 로봇 전체의 현재 상태.
     *
     * <p><b>목록의 주인은 {@code robots} 다.</b> Gold 두 테이블은 {@code LEFT JOIN} 이라
     * 스냅샷에 없는 로봇도 행으로 나온다 — 로봇 관리 화면과 행 수가 어긋나면 안 된다.
     */
    List<RobotStatusRow> robotStatuses(@Param("runId") String runId,
                                       @Param("teamId") Long teamId);

    /** 로봇 하나의 일별 KPI. 임무·명령({@code daily_activity})과 가동({@code daily_operations})을 합친다. */
    List<RobotDailyActivityRow> robotDailyActivity(@Param("runId") String runId,
                                                   @Param("deviceId") String deviceId,
                                                   @Param("from") LocalDate from,
                                                   @Param("to") LocalDate to);

    List<RobotMissionRow> robotMissions(@Param("runId") String runId,
                                        @Param("deviceId") String deviceId,
                                        @Param("status") String status,
                                        @Param("offset") int offset,
                                        @Param("limit") int limit);

    long countRobotMissions(@Param("runId") String runId,
                            @Param("deviceId") String deviceId,
                            @Param("status") String status);

    List<RobotFaultRow> robotFaults(@Param("runId") String runId,
                                    @Param("deviceId") String deviceId,
                                    @Param("openOnly") boolean openOnly);

    /** 분 단위 센서 집계. 기간 상한(24h)은 서비스가 막는다 — 1440행/일이라 무제한이면 응답이 터진다. */
    List<RobotTelemetryRow> robotTelemetry(@Param("runId") String runId,
                                           @Param("deviceId") String deviceId,
                                           @Param("from") LocalDateTime from,
                                           @Param("to") LocalDateTime to);
}
