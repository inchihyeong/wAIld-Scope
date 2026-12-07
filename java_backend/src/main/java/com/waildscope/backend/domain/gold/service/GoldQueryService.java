package com.waildscope.backend.domain.gold.service;

import com.waildscope.backend.domain.gold.dto.GoldDateRange;
import com.waildscope.backend.domain.gold.dto.GoldItemsResponse;
import com.waildscope.backend.domain.gold.dto.GoldPageResponse;
import com.waildscope.backend.domain.gold.dto.GoldSnapshotMeta;
import com.waildscope.backend.domain.gold.dto.RobotDailyActivityRow;
import com.waildscope.backend.domain.gold.dto.RobotFaultRow;
import com.waildscope.backend.domain.gold.dto.RobotMissionRow;
import com.waildscope.backend.domain.gold.dto.RobotStatusRow;
import com.waildscope.backend.domain.gold.dto.RobotTelemetryRow;
import com.waildscope.backend.domain.gold.dto.SpeciesGridRow;
import com.waildscope.backend.domain.gold.dto.SpeciesSummaryRow;
import com.waildscope.backend.domain.gold.mapper.GoldQueryMapper;
import com.waildscope.backend.domain.gold.vo.GoldProjectionRun;
import com.waildscope.backend.domain.gold.vo.SpeciesSummaryGroupBy;
import com.waildscope.backend.domain.robot.service.RobotAccessValidator;
import com.waildscope.backend.domain.robot.vo.Robot;
import com.waildscope.backend.domain.team.service.TeamService;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Gold 스냅샷 조회. 화면 요구는 docs/CORE_AI_GOLD_API_HANDOFF.md 2장이 정본이다.
 *
 * <h2>여기서 계산하는 것은 평균뿐이다</h2>
 * Gold 는 Core AI 가 이미 집계해 둔 결과라 서버가 다시 셀 것이 없다. 유일한 예외가
 * <b>여러 행을 묶을 때의 신뢰도 평균</b>인데, 저장된 {@code average_*} 를 다시 평균 내면
 * 행마다 표본 수가 달라 <b>숫자가 조용히 틀린다</b> — 매퍼 XML 에서 {@code SUM/SUM} 으로 다시 만든다.
 *
 * <p><b>성공률은 재계산하지 않는다.</b> 분모가 "종료된 이벤트" 라 우리가 만들 수 없다
 * ({@link RobotDailyActivityRow} 주석 참고).
 *
 * <h2>세대(ACTIVE run)를 요청마다 한 번만 찾는다</h2>
 * 조회는 {@code ACTIVE} 인 스냅샷만 본다. 없으면(아직 한 번도 못 받았으면) 예외가 아니라
 * <b>빈 목록 + {@code snapshot: null}</b> 이다 — 파이프라인이 아직 안 붙은 것과 그날 데이터가
 * 없는 것을 프론트가 구분해야 빈 화면에 무엇을 띄울지 정할 수 있다.
 */
@Service
@RequiredArgsConstructor
public class GoldQueryService {

    /** 텔레메트리 조회 상한. 로봇당 1440행/일이라 이틀만 잡아도 라인차트가 그릴 수 없는 양이 된다. */
    private static final Duration MAX_TELEMETRY_RANGE = Duration.ofHours(24);

    private static final int MAX_PAGE_SIZE = 100;
    private static final int DEFAULT_PAGE_SIZE = 20;

    private final GoldQueryMapper goldQueryMapper;
    private final TeamService teamService;
    private final RobotAccessValidator robotAccessValidator;

    /** 종별·일별·장치별 관측 지표 (핸드오프 2.1). */
    public GoldItemsResponse<SpeciesSummaryRow> speciesSummary(
            Long teamId, Long userId, GoldDateRange range,
            String species, String robotUid, SpeciesSummaryGroupBy groupBy) {

        teamService.requireMember(teamId, userId);
        GoldProjectionRun run = activeRun();
        String deviceId = deviceIdOf(robotUid, userId);

        List<SpeciesSummaryRow> items = goldQueryMapper.speciesSummary(
                runIdOf(run), teamId, range.from(), range.to(), species, deviceId, groupBy.name());

        return GoldItemsResponse.of(GoldSnapshotMeta.of(run), items);
    }

    /** GPS 0.01도 격자 밀도 (핸드오프 2.2). */
    public GoldItemsResponse<SpeciesGridRow> speciesGrid(
            Long teamId, Long userId, GoldDateRange range, String species, String robotUid) {

        teamService.requireMember(teamId, userId);
        GoldProjectionRun run = activeRun();
        String deviceId = deviceIdOf(robotUid, userId);

        List<SpeciesGridRow> items = goldQueryMapper.speciesGrid(
                runIdOf(run), teamId, range.from(), range.to(), species, deviceId);

        return GoldItemsResponse.of(GoldSnapshotMeta.of(run), items);
    }

    /** 팀 로봇 전체의 현재 상태 (핸드오프 2.4). 스냅샷에 없는 로봇도 행으로 나온다. */
    public GoldItemsResponse<RobotStatusRow> robotStatuses(Long teamId, Long userId) {
        teamService.requireMember(teamId, userId);
        GoldProjectionRun run = activeRun();

        return GoldItemsResponse.of(GoldSnapshotMeta.of(run),
                goldQueryMapper.robotStatuses(runIdOf(run), teamId));
    }

    /** 로봇 하나의 일별 운영 KPI (핸드오프 2.4). */
    public GoldItemsResponse<RobotDailyActivityRow> robotDailyActivity(
            String robotUid, Long userId, GoldDateRange range) {

        Robot robot = robotAccessValidator.requireMember(robotUid, userId);
        GoldProjectionRun run = activeRun();

        return GoldItemsResponse.of(GoldSnapshotMeta.of(run), goldQueryMapper.robotDailyActivity(
                runIdOf(run), robot.getDeviceId(), range.from(), range.to()));
    }

    /**
     * 임무 이력 (핸드오프 2.4). <b>종료된 임무만</b> 있다.
     *
     * @param status {@code MISSION_COMPLETED} / {@code MISSION_FAILED}. {@code null} 이면 전부
     */
    public GoldPageResponse<RobotMissionRow> robotMissions(
            String robotUid, Long userId, String status, int page, int size) {

        Robot robot = robotAccessValidator.requireMember(robotUid, userId);
        GoldProjectionRun run = activeRun();

        int safePage = Math.max(page, 0);
        int safeSize = clampSize(size);
        String runId = runIdOf(run);
        String deviceId = robot.getDeviceId();

        long total = goldQueryMapper.countRobotMissions(runId, deviceId, status);
        // 총계가 0이면 목록 쿼리를 돌릴 이유가 없다. 로봇 6모델이 전부 비어 있는 지금 이 분기가 매번 탄다.
        List<RobotMissionRow> items = (total == 0)
                ? List.of()
                : goldQueryMapper.robotMissions(runId, deviceId, status, safePage * safeSize, safeSize);

        return GoldPageResponse.of(GoldSnapshotMeta.of(run), items, safePage, safeSize, total);
    }

    /** 장애 이력 (핸드오프 2.4). 미해제가 맨 위로 온다. */
    public GoldItemsResponse<RobotFaultRow> robotFaults(String robotUid, Long userId, boolean openOnly) {
        Robot robot = robotAccessValidator.requireMember(robotUid, userId);
        GoldProjectionRun run = activeRun();

        return GoldItemsResponse.of(GoldSnapshotMeta.of(run),
                goldQueryMapper.robotFaults(runIdOf(run), robot.getDeviceId(), openOnly));
    }

    /**
     * 분 단위 텔레메트리 (핸드오프 2.4).
     *
     * <p><b>{@code from}/{@code to} 는 UTC 시각이다</b> — 다른 Gold 조회가 KST 발생일을 쓰는 것과 다르다.
     * 원본 {@code observed_minute} 이 UTC 분 버킷이라 그대로 맞춘다.
     *
     * <p>기간을 안 주면 최근 24시간. 24시간을 넘기면 400 이다 — 자르지 않고 거절하는 이유는,
     * 조용히 잘라 주면 <b>없는 구간이 "데이터가 없는 시간" 으로 보이기</b> 때문이다.
     */
    public GoldItemsResponse<RobotTelemetryRow> robotTelemetry(
            String robotUid, Long userId, LocalDateTime from, LocalDateTime to) {

        Robot robot = robotAccessValidator.requireMember(robotUid, userId);

        LocalDateTime resolvedTo = (to != null)
                ? to
                : LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        LocalDateTime resolvedFrom = (from != null) ? from : resolvedTo.minus(MAX_TELEMETRY_RANGE);

        if (!resolvedFrom.isBefore(resolvedTo)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "from 은 to 보다 앞서야 합니다.");
        }
        if (Duration.between(resolvedFrom, resolvedTo).compareTo(MAX_TELEMETRY_RANGE) > 0) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "텔레메트리 조회 기간은 최대 " + MAX_TELEMETRY_RANGE.toHours() + "시간입니다.");
        }

        GoldProjectionRun run = activeRun();
        return GoldItemsResponse.of(GoldSnapshotMeta.of(run), goldQueryMapper.robotTelemetry(
                runIdOf(run), robot.getDeviceId(), resolvedFrom, resolvedTo));
    }

    private GoldProjectionRun activeRun() {
        return goldQueryMapper.findActiveRun().orElse(null);
    }

    /**
     * {@code null} 이면 매퍼의 {@code gold_run_id = NULL} 이 참이 되지 않아 자연히 0행이다.
     * "스냅샷 없음" 을 예외로 만들지 않는 이유는 {@link GoldItemsResponse} 주석에 적었다.
     */
    private static String runIdOf(GoldProjectionRun run) {
        return run == null ? null : run.getGoldRunId();
    }

    /**
     * 선택 필터로 들어온 {@code robotUid} 를 Gold 의 매핑 키인 {@code deviceId} 로 바꾼다.
     *
     * <p>경로·파라미터는 {@code robotUid} 로 통일한다 — 핸드오프 문서는 {@code deviceId} 로 적었지만
     * REST 경로의 로봇 식별자는 전부 {@code robotUid} 이고, 여기만 다르면 프론트가 두 식별자를
     * 섞어 들고 다녀야 한다. 변환은 서버가 한 줄로 한다.
     *
     * <p><b>여기서 권한도 같이 본다.</b> 없는 로봇은 404, 남의 팀 로봇은 403 이다 —
     * 팀 필터에만 맡기면 남의 로봇 uid 로 조회했을 때 "빈 결과" 가 나와 존재 여부를 떠보게 된다.
     */
    private String deviceIdOf(String robotUid, Long userId) {
        if (robotUid == null || robotUid.isBlank()) {
            return null;
        }
        return robotAccessValidator.requireMember(robotUid.trim(), userId).getDeviceId();
    }

    private static int clampSize(int size) {
        if (size <= 0) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }
}
