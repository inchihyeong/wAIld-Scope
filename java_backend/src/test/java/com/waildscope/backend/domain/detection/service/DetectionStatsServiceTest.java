package com.waildscope.backend.domain.detection.service;

import com.waildscope.backend.domain.detection.dto.HourlyStatsResponse;
import com.waildscope.backend.domain.detection.dto.SpeciesStatsResponse;
import com.waildscope.backend.domain.detection.dto.SpeciesStatsResponse.SpeciesCount;
import com.waildscope.backend.domain.detection.dto.StatsPeriod;
import com.waildscope.backend.domain.detection.dto.StatsSummaryResponse;
import com.waildscope.backend.domain.detection.mapper.DetectionStatsMapper;
import com.waildscope.backend.domain.detection.mapper.DetectionStatsMapper.Aggregate;
import com.waildscope.backend.domain.detection.mapper.DetectionStatsMapper.DailyCount;
import com.waildscope.backend.domain.detection.mapper.DetectionStatsMapper.HourCount;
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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 틀리면 사고가 나는 것들 —
 * 남의 팀 통계 차단, 증감률 분모 0, 빈 버킷 채우기, 비교군 구간.
 */
@ExtendWith(MockitoExtension.class)
class DetectionStatsServiceTest {

    private static final Long TEAM_ID = 4L;
    private static final Long USER_ID = 11L;

    @Mock DetectionStatsMapper detectionStatsMapper;
    @Mock TeamService teamService;
    @InjectMocks DetectionStatsService service;

    private static StatsPeriod period() {
        return StatsPeriod.of(TEAM_ID,
                LocalDateTime.parse("2026-10-01T00:00:00"),
                LocalDateTime.parse("2026-10-03T00:00:00"),
                null, null);
    }

    /** 파편화가 없는(트랙 1개 = 방문 1회) 경우. 기존 검증은 전부 이 전제다. */
    private static Aggregate aggregate(long count, String avg, long verified) {
        return new Aggregate(count, count, new BigDecimal(avg), verified);
    }

    @Nested
    @DisplayName("권한")
    class Access {

        /** 팀 소속이 곧 감지 접근 권한이다. 여기가 뚫리면 남의 팀 관측 통계가 새어 나간다. */
        @Test
        @DisplayName("팀원이 아니면 집계 쿼리를 아예 돌리지 않는다")
        void blocksNonMemberBeforeQuery() {
            willThrow(new BusinessException(ErrorCode.FORBIDDEN_TEAM, "소속 팀이 아닙니다."))
                    .given(teamService).requireMember(TEAM_ID, USER_ID);

            assertThatThrownBy(() -> service.summary(period(), USER_ID))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN_TEAM);

            verify(detectionStatsMapper, never()).aggregate(any());
        }
    }

    @Nested
    @DisplayName("summary")
    class Summary {

        private void stubDistribution(List<SpeciesCount> distribution) {
            given(detectionStatsMapper.speciesDistribution(any())).willReturn(distribution);
        }

        @Test
        @DisplayName("증감률은 직전 기간 대비 비율이다")
        void computesDeltaAgainstPreviousPeriod() {
            given(detectionStatsMapper.aggregate(any())).willReturn(aggregate(112, "0.9000", 50));
            given(detectionStatsMapper.countBy(any())).willReturn(100L);
            stubDistribution(List.of(new SpeciesCount("water_deer", 112)));

            StatsSummaryResponse response = service.summary(period(), USER_ID);

            assertThat(response.detectionCountDelta()).isEqualByComparingTo("0.12");
        }

        /** 0 을 주면 화면에 "증감 없음" 으로 표시돼 "비교할 게 없다" 와 구분되지 않는다. */
        @Test
        @DisplayName("직전 기간이 0건이면 증감률은 null 이다")
        void deltaIsNullWhenNoComparisonData() {
            given(detectionStatsMapper.aggregate(any())).willReturn(aggregate(30, "0.9000", 0));
            given(detectionStatsMapper.countBy(any())).willReturn(0L);
            stubDistribution(List.of(new SpeciesCount("water_deer", 30)));

            assertThat(service.summary(period(), USER_ID).detectionCountDelta()).isNull();
        }

        @Test
        @DisplayName("비교군은 직전 동일 길이 기간을 조회한다")
        void queriesPreviousPeriodForComparison() {
            given(detectionStatsMapper.aggregate(any())).willReturn(aggregate(1, "0.5000", 0));
            given(detectionStatsMapper.countBy(any())).willReturn(1L);
            stubDistribution(List.of(new SpeciesCount("water_deer", 1)));

            service.summary(period(), USER_ID);

            ArgumentCaptor<StatsPeriod> captor = ArgumentCaptor.forClass(StatsPeriod.class);
            verify(detectionStatsMapper).countBy(captor.capture());
            assertThat(captor.getValue().from()).isEqualTo(LocalDateTime.parse("2026-09-29T00:00:00"));
            assertThat(captor.getValue().to()).isEqualTo(LocalDateTime.parse("2026-10-01T00:00:00"));
        }

        @Test
        @DisplayName("검수율은 VERIFIED + CORRECTED 를 전체로 나눈 값이다")
        void verifiedRatioCountsCorrectedAsReviewed() {
            given(detectionStatsMapper.aggregate(any())).willReturn(aggregate(200, "0.9412", 124));
            given(detectionStatsMapper.countBy(any())).willReturn(180L);
            stubDistribution(List.of(new SpeciesCount("water_deer", 200)));

            StatsSummaryResponse response = service.summary(period(), USER_ID);

            assertThat(response.verifiedRatio()).isEqualByComparingTo("0.62");
            assertThat(response.verifiedCount()).isEqualTo(124);
        }

        /** 종 수·최다 종을 따로 세면 /stats/species 와 숫자가 갈린다 (FE 리뷰 지적 9번). */
        @Test
        @DisplayName("종 수와 최다 종은 분포 하나에서 나온다")
        void speciesCountAndTopComeFromSameDistribution() {
            given(detectionStatsMapper.aggregate(any())).willReturn(aggregate(100, "0.9000", 0));
            given(detectionStatsMapper.countBy(any())).willReturn(0L);
            stubDistribution(List.of(
                    new SpeciesCount("water_deer", 60),
                    new SpeciesCount("wild_boar", 30),
                    new SpeciesCount("raccoon_dog", 10)));

            StatsSummaryResponse response = service.summary(period(), USER_ID);

            assertThat(response.speciesCount()).isEqualTo(3);
            assertThat(response.topSpecies().species()).isEqualTo("water_deer");
            assertThat(response.topSpecies().count()).isEqualTo(60);
            assertThat(response.topSpecies().ratio()).isEqualByComparingTo("0.6");
        }

        @Test
        @DisplayName("0건이면 topSpecies 는 null 이고 나머지는 0 이다")
        void emptyPeriodYieldsNullTopSpecies() {
            given(detectionStatsMapper.aggregate(any())).willReturn(aggregate(0, "0", 0));
            given(detectionStatsMapper.countBy(any())).willReturn(0L);
            stubDistribution(List.of());

            StatsSummaryResponse response = service.summary(period(), USER_ID);

            assertThat(response.topSpecies()).isNull();
            assertThat(response.speciesCount()).isZero();
            assertThat(response.verifiedRatio()).isEqualByComparingTo("0");
        }

        /** 빠뜨리면 그 날이 스파크라인에서 사라져 추세가 왜곡된다. */
        @Test
        @DisplayName("데이터가 없는 날도 count 0 으로 채운다")
        void fillsMissingDaysWithZero() {
            given(detectionStatsMapper.aggregate(any())).willReturn(aggregate(5, "0.9000", 0));
            given(detectionStatsMapper.countBy(any())).willReturn(0L);
            stubDistribution(List.of(new SpeciesCount("water_deer", 5)));
            given(detectionStatsMapper.dailyCounts(any())).willReturn(List.of(
                    new DailyCount(LocalDate.of(2026, 10, 2), 5)));

            List<StatsSummaryResponse.TrendPoint> trend = service.summary(period(), USER_ID).trend();

            assertThat(trend).extracting(StatsSummaryResponse.TrendPoint::date)
                    .containsExactly(LocalDate.of(2026, 10, 1),
                            LocalDate.of(2026, 10, 2),
                            LocalDate.of(2026, 10, 3));
            assertThat(trend).extracting(StatsSummaryResponse.TrendPoint::count)
                    .containsExactly(0L, 5L, 0L);
        }
    }

    @Nested
    @DisplayName("hourly")
    class Hourly {

        @Test
        @DisplayName("항상 24칸이고 빈 시각은 0 이다")
        void alwaysReturnsTwentyFourBuckets() {
            given(detectionStatsMapper.hourlyCounts(any()))
                    .willReturn(List.of(new HourCount(3, 12), new HourCount(22, 40)));

            HourlyStatsResponse response = service.hourly(period(), false, USER_ID);

            assertThat(response.items()).hasSize(24);
            assertThat(response.items().get(0).count()).isZero();
            assertThat(response.items().get(3).count()).isEqualTo(12);
            assertThat(response.items().get(22).count()).isEqualTo(40);
            assertThat(response.tz()).isEqualTo(StatsPeriod.DEFAULT_TZ);
        }

        /** null 이면 응답에서 필드가 통째로 빠진다 — "비교군 없음" 과 "비교군 0건" 을 가른다. */
        @Test
        @DisplayName("compare=false 면 compareCount 가 null 이다")
        void omitsCompareCountWhenNotRequested() {
            given(detectionStatsMapper.hourlyCounts(any())).willReturn(List.of());

            HourlyStatsResponse response = service.hourly(period(), false, USER_ID);

            assertThat(response.items()).allSatisfy(
                    bucket -> assertThat(bucket.compareCount()).isNull());
        }

        @Test
        @DisplayName("compare=true 면 직전 기간을 한 번 더 조회해 0 까지 채운다")
        void fillsCompareCountFromPreviousPeriod() {
            given(detectionStatsMapper.hourlyCounts(any()))
                    .willReturn(List.of(new HourCount(1, 5)))
                    .willReturn(List.of(new HourCount(1, 9)));

            HourlyStatsResponse response = service.hourly(period(), true, USER_ID);

            assertThat(response.items().get(1).count()).isEqualTo(5);
            assertThat(response.items().get(1).compareCount()).isEqualTo(9);
            assertThat(response.items().get(0).compareCount()).isZero();
        }
    }

    @Nested
    @DisplayName("species")
    class Species {

        @Test
        @DisplayName("total 은 항목 합계이고 speciesCount 는 항목 수다")
        void totalsMatchItems() {
            given(detectionStatsMapper.speciesDistribution(any())).willReturn(List.of(
                    new SpeciesCount("water_deer", 6430),
                    new SpeciesCount("raccoon_dog", 3572),
                    new SpeciesCount("wild_boar", 2143)));

            SpeciesStatsResponse response = service.species(period(), USER_ID);

            assertThat(response.total()).isEqualTo(12145);
            assertThat(response.speciesCount()).isEqualTo(3);
        }

        @Test
        @DisplayName("0건이면 빈 목록이다")
        void emptyDistribution() {
            given(detectionStatsMapper.speciesDistribution(any())).willReturn(List.of());

            SpeciesStatsResponse response = service.species(period(), USER_ID);

            assertThat(response.items()).isEmpty();
            assertThat(response.total()).isZero();
        }
    }
}
