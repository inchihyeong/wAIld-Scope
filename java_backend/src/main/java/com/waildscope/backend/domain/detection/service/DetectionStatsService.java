package com.waildscope.backend.domain.detection.service;

import com.waildscope.backend.domain.detection.dto.HourlyStatsResponse;
import com.waildscope.backend.domain.detection.dto.SpeciesStatsResponse;
import com.waildscope.backend.domain.detection.dto.StatsPeriod;
import com.waildscope.backend.domain.detection.dto.StatsSummaryResponse;
import com.waildscope.backend.domain.detection.mapper.DetectionStatsMapper;
import com.waildscope.backend.domain.team.service.TeamService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 통계 3종. 정본은 docs/API_SPEC.md 5.5~5.7.
 *
 * <p>집계 기준(오탐 제외 · 정정값 사용 · 반열림 기간)은 전부
 * {@code DetectionStatsMapper.xml} 의 {@code statsWhere} 한 곳에 있다.
 */
@Service
@RequiredArgsConstructor
public class DetectionStatsService {

    /** 비율은 소수 4자리로 준다. 반올림 표시는 프론트가 한다. */
    private static final int RATIO_SCALE = 4;

    private static final int HOURS_PER_DAY = 24;

    private final DetectionStatsMapper detectionStatsMapper;
    private final TeamService teamService;

    public StatsSummaryResponse summary(StatsPeriod period, Long userId) {
        teamService.requireMember(period.teamId(), userId);

        DetectionStatsMapper.Aggregate aggregate = detectionStatsMapper.aggregate(period);
        long total = aggregate.detectionCount();

        // 종 수·최다 종을 따로 세지 않고 분포 하나로 낸다.
        // COUNT(DISTINCT ...) 를 따로 돌리면 /stats/species 와 WHERE 가 어긋날 여지가 생긴다.
        List<SpeciesStatsResponse.SpeciesCount> distribution =
                detectionStatsMapper.speciesDistribution(period);

        long previousCount = detectionStatsMapper.countBy(period.previous());

        return new StatsSummaryResponse(
                total,
                aggregate.trackCount(),
                delta(total, previousCount),
                aggregate.avgConfidence(),
                distribution.size(),
                topSpecies(distribution, total),
                // ★ 분모가 trackCount 다. 검수는 행 단위로 하는데 total 은 관측 단위(DISTINCT)라
                //    섞으면 검수율이 100% 를 넘는다 - 관측 17회가 트랙 38건이고 그중 20건을
                //    검수하면 20/17 = 117% 다. 분자·분모를 같은 단위로 맞춘다.
                ratio(aggregate.verifiedCount(), aggregate.trackCount()),
                aggregate.verifiedCount(),
                period.tz(),
                trend(period));
    }

    public HourlyStatsResponse hourly(StatsPeriod period, boolean compare, Long userId) {
        teamService.requireMember(period.teamId(), userId);

        Map<Integer, Long> counts = toHourMap(detectionStatsMapper.hourlyCounts(period));
        Map<Integer, Long> compareCounts = compare
                ? toHourMap(detectionStatsMapper.hourlyCounts(period.previous()))
                : Map.of();

        List<HourlyStatsResponse.HourBucket> items = new ArrayList<>(HOURS_PER_DAY);
        for (int hour = 0; hour < HOURS_PER_DAY; hour++) {
            // compare=false 면 null 이라 응답에서 필드가 통째로 빠진다 (HourBucket 주석 참조).
            Long compareCount = compare ? compareCounts.getOrDefault(hour, 0L) : null;
            items.add(new HourlyStatsResponse.HourBucket(
                    hour, counts.getOrDefault(hour, 0L), compareCount));
        }
        return new HourlyStatsResponse(period.tz(), items);
    }

    public SpeciesStatsResponse species(StatsPeriod period, Long userId) {
        teamService.requireMember(period.teamId(), userId);

        List<SpeciesStatsResponse.SpeciesCount> items =
                detectionStatsMapper.speciesDistribution(period);
        long total = items.stream().mapToLong(SpeciesStatsResponse.SpeciesCount::count).sum();

        return new SpeciesStatsResponse(items, total, items.size());
    }

    /**
     * 데이터가 없는 날을 0 으로 채운 일자별 추세.
     * 쿼리는 있는 날만 돌려주므로 기간 전체를 여기서 펼친다.
     */
    private List<StatsSummaryResponse.TrendPoint> trend(StatsPeriod period) {
        Map<LocalDate, Long> counts = new HashMap<>();
        for (DetectionStatsMapper.DailyCount row : detectionStatsMapper.dailyCounts(period)) {
            counts.put(row.date(), row.count());
        }

        List<LocalDate> dates = period.localDates();
        List<StatsSummaryResponse.TrendPoint> points = new ArrayList<>(dates.size());
        for (LocalDate date : dates) {
            points.add(new StatsSummaryResponse.TrendPoint(date, counts.getOrDefault(date, 0L)));
        }
        return points;
    }

    private static Map<Integer, Long> toHourMap(List<DetectionStatsMapper.HourCount> rows) {
        Map<Integer, Long> counts = new HashMap<>();
        for (DetectionStatsMapper.HourCount row : rows) {
            counts.put(row.hour(), row.count());
        }
        return counts;
    }

    /**
     * 직전 기간 대비 증감 비율.
     *
     * <p><b>비교 기간이 0건이면 {@code null} 이다.</b> 분모가 0이라 비율이 정의되지 않는데,
     * 0 으로 채우면 화면에 "증감 없음" 으로 표시돼 "비교할 게 없다" 와 구분되지 않는다.
     */
    private static BigDecimal delta(long current, long previous) {
        if (previous == 0) {
            return null;
        }
        return BigDecimal.valueOf(current - previous)
                .divide(BigDecimal.valueOf(previous), RATIO_SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal ratio(long part, long total) {
        if (total == 0) {
            return BigDecimal.ZERO.setScale(RATIO_SCALE, RoundingMode.UNNECESSARY);
        }
        return BigDecimal.valueOf(part)
                .divide(BigDecimal.valueOf(total), RATIO_SCALE, RoundingMode.HALF_UP);
    }

    private static StatsSummaryResponse.TopSpecies topSpecies(
            List<SpeciesStatsResponse.SpeciesCount> distribution, long total) {
        if (distribution.isEmpty()) {
            return null;
        }
        SpeciesStatsResponse.SpeciesCount top = distribution.get(0);
        return new StatsSummaryResponse.TopSpecies(top.species(), top.count(),
                ratio(top.count(), total));
    }
}
