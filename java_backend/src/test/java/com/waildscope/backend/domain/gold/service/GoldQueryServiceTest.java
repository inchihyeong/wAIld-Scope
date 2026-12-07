package com.waildscope.backend.domain.gold.service;

import com.waildscope.backend.domain.gold.dto.GoldDateRange;
import com.waildscope.backend.domain.gold.dto.GoldItemsResponse;
import com.waildscope.backend.domain.gold.dto.GoldPageResponse;
import com.waildscope.backend.domain.gold.dto.RobotMissionRow;
import com.waildscope.backend.domain.gold.dto.RobotStatusRow;
import com.waildscope.backend.domain.gold.dto.SpeciesSummaryRow;
import com.waildscope.backend.domain.gold.mapper.GoldQueryMapper;
import com.waildscope.backend.domain.gold.vo.GoldProjectionRun;
import com.waildscope.backend.domain.gold.vo.SpeciesSummaryGroupBy;
import com.waildscope.backend.domain.robot.service.RobotAccessValidator;
import com.waildscope.backend.domain.robot.vo.Robot;
import com.waildscope.backend.domain.team.service.TeamService;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 틀리면 사고가 나는 것들 —
 * <b>남의 팀·남의 로봇 데이터 차단</b>, ACTIVE 스냅샷이 없을 때 화면이 안 깨지는가,
 * 텔레메트리 기간 상한, 페이징 계산.
 *
 * <p>SQL 자체(세대 필터·팀 조인·평균 재집계)는 여기서 검증되지 않는다 — 매퍼가 목이라
 * {@code GoldQueryMapperIT} 가 실 MySQL 로 덮는다.
 */
@ExtendWith(MockitoExtension.class)
class GoldQueryServiceTest {

    private static final Long TEAM_ID = 4L;
    private static final Long USER_ID = 11L;
    private static final String ROBOT_UID = "robot-001";
    private static final String DEVICE_ID = "JIRI-CAM-01";
    private static final String RUN_ID = "gold-run-42";

    @Mock GoldQueryMapper goldQueryMapper;
    @Mock TeamService teamService;
    @Mock RobotAccessValidator robotAccessValidator;
    @InjectMocks GoldQueryService service;

    private static GoldProjectionRun activeRun() {
        return GoldProjectionRun.builder()
                .goldRunId(RUN_ID)
                .status(GoldProjectionRun.ACTIVE)
                .generatedAt(LocalDateTime.parse("2026-08-04T01:18:53"))
                .activatedAt(LocalDateTime.parse("2026-08-04T01:20:00"))
                .build();
    }

    private static Robot robot() {
        return Robot.builder().id(1L).teamId(TEAM_ID).robotUid(ROBOT_UID).deviceId(DEVICE_ID).build();
    }

    private static GoldDateRange range() {
        return GoldDateRange.of(LocalDate.parse("2026-08-01"), LocalDate.parse("2026-08-04"));
    }

    @Nested
    @DisplayName("권한")
    class Access {

        @Test
        @DisplayName("남의 팀 종 통계는 조회되지 않는다 - 매퍼까지 가지 않는다")
        void blocksOtherTeamSummary() {
            willThrow(new BusinessException(ErrorCode.FORBIDDEN_TEAM))
                    .given(teamService).requireMember(TEAM_ID, USER_ID);

            assertThatThrownBy(() -> service.speciesSummary(
                    TEAM_ID, USER_ID, range(), null, null, SpeciesSummaryGroupBy.SPECIES))
                    .isInstanceOf(BusinessException.class);

            verify(goldQueryMapper, never()).speciesSummary(
                    anyString(), anyLong(), any(), any(), any(), any(), anyString());
        }

        @Test
        @DisplayName("남의 팀 로봇의 일별 KPI 는 조회되지 않는다")
        void blocksOtherTeamRobot() {
            willThrow(new BusinessException(ErrorCode.FORBIDDEN_TEAM))
                    .given(robotAccessValidator).requireMember(ROBOT_UID, USER_ID);

            assertThatThrownBy(() -> service.robotDailyActivity(ROBOT_UID, USER_ID, range()))
                    .isInstanceOf(BusinessException.class);

            verify(goldQueryMapper, never()).robotDailyActivity(any(), any(), any(), any());
        }

        /**
         * ★ 필터로 들어온 {@code robotUid} 도 권한을 본다.
         *
         * <p>팀 조인에만 맡기면 남의 로봇 uid 로 조회했을 때 빈 결과가 나가는데,
         * 그건 "그 로봇이 없다" 와 구분되지 않아 값을 넣어 보며 떠볼 수 있다.
         */
        @Test
        @DisplayName("robotUid 필터도 권한 검증을 거친다")
        void validatesRobotFilter() {
            willThrow(new BusinessException(ErrorCode.ROBOT_NOT_FOUND))
                    .given(robotAccessValidator).requireMember("robot-999", USER_ID);

            assertThatThrownBy(() -> service.speciesSummary(
                    TEAM_ID, USER_ID, range(), null, "robot-999", SpeciesSummaryGroupBy.SPECIES))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.ROBOT_NOT_FOUND);
        }

        @Test
        @DisplayName("robotUid 필터를 deviceId 로 바꿔 매퍼에 넘긴다")
        void translatesRobotUidToDeviceId() {
            given(robotAccessValidator.requireMember(ROBOT_UID, USER_ID)).willReturn(robot());
            given(goldQueryMapper.findActiveRun()).willReturn(Optional.of(activeRun()));
            given(goldQueryMapper.speciesSummary(any(), any(), any(), any(), any(), any(), any()))
                    .willReturn(List.of());

            service.speciesSummary(TEAM_ID, USER_ID, range(), null, ROBOT_UID,
                    SpeciesSummaryGroupBy.SPECIES);

            ArgumentCaptor<String> deviceId = ArgumentCaptor.forClass(String.class);
            verify(goldQueryMapper).speciesSummary(eq(RUN_ID), eq(TEAM_ID), any(), any(),
                    isNull(), deviceId.capture(), eq("SPECIES"));
            assertThat(deviceId.getValue()).isEqualTo(DEVICE_ID);
        }
    }

    @Nested
    @DisplayName("ACTIVE 스냅샷이 없을 때")
    class NoSnapshot {

        /**
         * ★ 예외를 던지지 않는다. 아직 한 번도 못 받은 것과 그날 데이터가 없는 것을
         * 프론트가 구분할 수 있어야 빈 화면에 무엇을 띄울지 정한다.
         */
        @Test
        @DisplayName("snapshot=null + 빈 목록으로 응답한다")
        void returnsEmptyInsteadOfThrowing() {
            given(goldQueryMapper.findActiveRun()).willReturn(Optional.empty());
            given(goldQueryMapper.speciesSummary(any(), any(), any(), any(), any(), any(), any()))
                    .willReturn(List.of());

            GoldItemsResponse<SpeciesSummaryRow> response = service.speciesSummary(
                    TEAM_ID, USER_ID, range(), null, null, SpeciesSummaryGroupBy.SPECIES);

            assertThat(response.snapshot()).isNull();
            assertThat(response.items()).isEmpty();
        }

        /**
         * ★ {@code runId} 를 {@code null} 로 넘긴다.
         *
         * <p>매퍼의 {@code gold_run_id = NULL} 은 참이 되지 않아 자연히 0행이다. 여기서
         * 임의의 문자열을 넣으면 그 값과 우연히 같은 run 의 행이 나갈 수 있다.
         */
        @Test
        @DisplayName("runId 를 null 로 넘긴다")
        void passesNullRunId() {
            given(goldQueryMapper.findActiveRun()).willReturn(Optional.empty());
            given(goldQueryMapper.robotStatuses(any(), anyLong())).willReturn(List.of());

            service.robotStatuses(TEAM_ID, USER_ID);

            verify(goldQueryMapper).robotStatuses(isNull(), eq(TEAM_ID));
        }

        /**
         * 로봇 목록만은 Gold 없이도 나온다 — {@code robots} 가 주인이고 Gold 는 LEFT JOIN 이라
         * 스냅샷이 없어도 행이 사라지지 않는다. 로봇 관리 화면과 행 수가 어긋나면 안 된다.
         */
        @Test
        @DisplayName("로봇 상태는 스냅샷이 없어도 로봇 행 자체는 나온다")
        void keepsRobotRowsWithoutSnapshot() {
            given(goldQueryMapper.findActiveRun()).willReturn(Optional.empty());
            given(goldQueryMapper.robotStatuses(any(), anyLong())).willReturn(List.of(
                    new RobotStatusRow(ROBOT_UID, DEVICE_ID, "1번 산악로봇",
                            null, null, null, null, null, null, null, null, null, null, null,
                            null, null, null, null, null, null, null, null, null, null, null, null)));

            GoldItemsResponse<RobotStatusRow> response = service.robotStatuses(TEAM_ID, USER_ID);

            assertThat(response.items()).hasSize(1);
            assertThat(response.items().get(0).batteryPercent()).isNull();
        }
    }

    @Nested
    @DisplayName("텔레메트리 기간")
    class TelemetryRange {

        /** 자르지 않고 거절한다. 조용히 자르면 없는 구간이 "데이터가 없는 시간" 으로 보인다. */
        @Test
        @DisplayName("24시간을 넘기면 400 이다")
        void rejectsRangeOverOneDay() {
            given(robotAccessValidator.requireMember(ROBOT_UID, USER_ID)).willReturn(robot());

            assertThatThrownBy(() -> service.robotTelemetry(ROBOT_UID, USER_ID,
                    LocalDateTime.parse("2026-08-01T00:00:00"),
                    LocalDateTime.parse("2026-08-02T00:00:01")))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);

            verify(goldQueryMapper, never()).robotTelemetry(any(), any(), any(), any());
        }

        @Test
        @DisplayName("정확히 24시간은 통과한다")
        void allowsExactlyOneDay() {
            given(robotAccessValidator.requireMember(ROBOT_UID, USER_ID)).willReturn(robot());
            given(goldQueryMapper.findActiveRun()).willReturn(Optional.of(activeRun()));
            given(goldQueryMapper.robotTelemetry(any(), any(), any(), any())).willReturn(List.of());

            service.robotTelemetry(ROBOT_UID, USER_ID,
                    LocalDateTime.parse("2026-08-01T00:00:00"),
                    LocalDateTime.parse("2026-08-02T00:00:00"));

            verify(goldQueryMapper).robotTelemetry(eq(RUN_ID), eq(DEVICE_ID),
                    eq(LocalDateTime.parse("2026-08-01T00:00:00")),
                    eq(LocalDateTime.parse("2026-08-02T00:00:00")));
        }

        @Test
        @DisplayName("from 이 to 보다 뒤면 400 이다")
        void rejectsReversedRange() {
            given(robotAccessValidator.requireMember(ROBOT_UID, USER_ID)).willReturn(robot());

            assertThatThrownBy(() -> service.robotTelemetry(ROBOT_UID, USER_ID,
                    LocalDateTime.parse("2026-08-02T00:00:00"),
                    LocalDateTime.parse("2026-08-01T00:00:00")))
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        @DisplayName("기간을 생략하면 최근 24시간이다")
        void defaultsToLastDay() {
            given(robotAccessValidator.requireMember(ROBOT_UID, USER_ID)).willReturn(robot());
            given(goldQueryMapper.findActiveRun()).willReturn(Optional.of(activeRun()));
            given(goldQueryMapper.robotTelemetry(any(), any(), any(), any())).willReturn(List.of());

            service.robotTelemetry(ROBOT_UID, USER_ID, null, null);

            ArgumentCaptor<LocalDateTime> from = ArgumentCaptor.forClass(LocalDateTime.class);
            ArgumentCaptor<LocalDateTime> to = ArgumentCaptor.forClass(LocalDateTime.class);
            verify(goldQueryMapper).robotTelemetry(any(), any(), from.capture(), to.capture());

            assertThat(ChronoUnit.HOURS.between(from.getValue(), to.getValue())).isEqualTo(24);
        }
    }

    @Nested
    @DisplayName("임무 이력 페이징")
    class Missions {

        /** 총계가 0이면 목록 쿼리를 돌릴 이유가 없다 — 로봇 모델이 전부 비어 있는 지금 매번 타는 분기다. */
        @Test
        @DisplayName("총계가 0이면 목록 쿼리를 돌리지 않는다")
        void skipsListQueryWhenEmpty() {
            given(robotAccessValidator.requireMember(ROBOT_UID, USER_ID)).willReturn(robot());
            given(goldQueryMapper.findActiveRun()).willReturn(Optional.of(activeRun()));
            given(goldQueryMapper.countRobotMissions(RUN_ID, DEVICE_ID, null)).willReturn(0L);

            GoldPageResponse<RobotMissionRow> response =
                    service.robotMissions(ROBOT_UID, USER_ID, null, 0, 20);

            assertThat(response.items()).isEmpty();
            assertThat(response.totalElements()).isZero();
            assertThat(response.hasNext()).isFalse();
            verify(goldQueryMapper, never()).robotMissions(any(), any(), any(), anyInt(), anyInt());
        }

        @Test
        @DisplayName("size 는 100 으로 자르고 page 는 음수를 0 으로 올린다")
        void clampsPaging() {
            given(robotAccessValidator.requireMember(ROBOT_UID, USER_ID)).willReturn(robot());
            given(goldQueryMapper.findActiveRun()).willReturn(Optional.of(activeRun()));
            given(goldQueryMapper.countRobotMissions(RUN_ID, DEVICE_ID, null)).willReturn(250L);
            given(goldQueryMapper.robotMissions(any(), any(), any(), anyInt(), anyInt()))
                    .willReturn(List.of());

            GoldPageResponse<RobotMissionRow> response =
                    service.robotMissions(ROBOT_UID, USER_ID, null, -3, 5000);

            assertThat(response.page()).isZero();
            assertThat(response.size()).isEqualTo(100);
            assertThat(response.totalPages()).isEqualTo(3);
            assertThat(response.hasNext()).isTrue();
            verify(goldQueryMapper).robotMissions(RUN_ID, DEVICE_ID, null, 0, 100);
        }
    }

    @Test
    @DisplayName("응답에 스냅샷 기준 시각이 실린다 - 화면이 값의 나이를 알 수 있어야 한다")
    void exposesSnapshotMeta() {
        given(goldQueryMapper.findActiveRun()).willReturn(Optional.of(activeRun()));
        given(goldQueryMapper.speciesGrid(any(), any(), any(), any(), any(), any()))
                .willReturn(List.of());

        var response = service.speciesGrid(TEAM_ID, USER_ID, range(), null, null);

        assertThat(response.snapshot().goldRunId()).isEqualTo(RUN_ID);
        assertThat(response.snapshot().generatedAt())
                .isEqualTo(LocalDateTime.parse("2026-08-04T01:18:53"));
    }
}
