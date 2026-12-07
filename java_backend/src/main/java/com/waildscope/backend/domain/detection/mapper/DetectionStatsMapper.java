package com.waildscope.backend.domain.detection.mapper;

import com.waildscope.backend.domain.detection.dto.SpeciesStatsResponse;
import com.waildscope.backend.domain.detection.dto.StatsPeriod;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 통계 집계. 조회({@link DetectionMapper})와 파일을 나눈 이유는 WHERE 가 다르기 때문이다 —
 * 목록은 {@code includeFalsePositive} 로 오탐을 포함할 수 있지만
 * <b>통계는 언제나 오탐을 뺀다.</b> 한 XML 에 두면 두 기준이 섞인다.
 */
@Mapper
public interface DetectionStatsMapper {

    /** 건수 · 평균 신뢰도 · 검수 완료 건수를 한 번에. 세 번 스캔할 이유가 없다. */
    Aggregate aggregate(@Param("p") StatsPeriod period);

    /**
     * 관측 횟수만. 증감률의 비교군을 셀 때 쓴다 — 평균·검수율은 필요 없다.
     *
     * <p>{@link Aggregate#detectionCount()} 와 <b>반드시 같은 단위</b>여야 한다.
     * 한쪽만 트랙 수면 트래커 파편화가 그대로 증감률로 나간다.
     */
    long countBy(@Param("p") StatsPeriod period);

    /**
     * 종별 건수, 많은 순.
     * {@code /stats/species} 와 {@code /stats/summary} 의 {@code topSpecies} 가 이걸 공유한다.
     */
    List<SpeciesStatsResponse.SpeciesCount> speciesDistribution(@Param("p") StatsPeriod period);

    /** 일자별 건수. <b>데이터가 있는 날만</b> 나오므로 빈 날 채우기는 서비스가 한다. */
    List<DailyCount> dailyCounts(@Param("p") StatsPeriod period);

    /** 시간대별 건수. 위와 같이 <b>있는 시각만</b> 나온다. 24칸 채우기는 서비스가 한다. */
    List<HourCount> hourlyCounts(@Param("p") StatsPeriod period);

    /**
     * @param detectionCount <b>관측 횟수</b>({@code COUNT(DISTINCT encounter_id)}) — 동물이 몇 번
     *                       나타났나. 행 수가 아니다.
     * @param trackCount     <b>행 수</b>({@code COUNT(*)}) — 트래커가 만든 트랙 수.
     *                       {@code trackCount / detectionCount} 가 곧 파편화 배율이다
     *                       (Core AI 실측 2.24). 화면 KPI 로 쓰지 말 것 — 트래커가 좋아지면
     *                       줄어들어서 "탐지가 줄었다" 로 읽힌다.
     * @param avgConfidence  0건이면 {@code AVG} 가 NULL 이라 SQL 에서 0 으로 떨어뜨린다.
     * @param verifiedCount  {@code VERIFIED} + {@code CORRECTED}. 종을 고친 것도 사람이 본 것이다.
     *                       <b>행 단위</b>다 — 검수를 행 단위로 하므로 분모도 {@code trackCount} 다.
     */
    record Aggregate(long detectionCount, long trackCount, BigDecimal avgConfidence, long verifiedCount) {
    }

    record DailyCount(LocalDate date, long count) {
    }

    record HourCount(int hour, long count) {
    }
}
