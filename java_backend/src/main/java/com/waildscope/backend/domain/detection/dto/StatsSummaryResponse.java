package com.waildscope.backend.domain.detection.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * KPI 카드 4개 + 스파크라인. 정본은 docs/API_SPEC.md 5.5.
 *
 * <p><b>{@code FALSE_POSITIVE} 는 전부 빠진 숫자다</b> (1.2). 사람이 "오탐" 이라고 지운 걸로
 * 그래프를 그리면 검수 기능 자체가 무의미해진다. 종은 정정값 기준이다 —
 * {@code COALESCE(species_corrected, species)} (1.3).
 *
 * <p><b>검수가 진행되면 같은 기간의 숫자가 바뀐다.</b> 미검수는 포함이고 오탐은 제외라
 * 어제 뽑은 값과 오늘 값이 다를 수 있다. 막지 않는 것이 맞다 — 오탐인 걸 알면서 통계에
 * 넣는 쪽이 더 나쁘다. 대신 화면이 "언제 기준" 인지 표시해야 한다 (docs/0729review.md 2-1).
 * 미검수 건수는 {@code detectionCount - verifiedCount} 로 프론트가 바로 얻는다.
 *
 * @param detectionCount      <b>관측 횟수</b> — 동물이 몇 번 나타났나
 *                            ({@code COUNT(DISTINCT encounter_id)}). 행 수가 아니다.
 * @param trackCount          <b>트랙 수</b>({@code COUNT(*)}). 엣지 트래커가 한 마리를 여러
 *                            트랙으로 쪼개서 나온 원본 행 수다. <b>KPI 로 그리지 말 것</b> —
 *                            트래커가 좋아지면 줄어들어 "탐지가 줄었다" 로 읽힌다.
 *                            {@code trackCount / detectionCount} 가 파편화 배율이라
 *                            파이프라인 진단·검수 큐 규모 표시에만 쓴다.
 * @param detectionCountDelta 직전 동일 길이 기간 대비 증감 <b>비율</b>({@code 0.125} = ↑12.5%).
 *                            <b>비교 기간이 0건이면 {@code null}</b> — {@code 0} 을 주면
 *                            "증감 없음" 으로 잘못 표시된다.
 * @param avgConfidence       {@code AVG(confidence)} 원본. 반올림은 프론트가 한다.
 * @param speciesCount        실제 관측된 종 수. 도넛 범례의 "기타" 는 종이 아니라 세지 않는다.
 * @param topSpecies          최다 종. <b>0건이면 {@code null}</b>.
 * @param verifiedRatio       검수율 = ({@code VERIFIED} + {@code CORRECTED}) / <b>{@code trackCount}</b>.
 *                            검수를 행 단위로 하므로 분모도 행 수다 — {@code detectionCount} 로
 *                            나누면 100% 를 넘는다.
 *                            제어 미착수로 항상 0 인 가동시간 카드를 대체한 지표다 (0.2).
 * @param trend               일자별 건수. <b>빈 날도 {@code count: 0} 으로 들어간다.</b>
 * @param tz                  {@code trend} 의 날짜를 끊은 기준 타임존. 없으면 프론트가
 *                            UTC 인지 KST 인지 알 수 없다 (FE 리뷰 지적 3번).
 */
public record StatsSummaryResponse(
        long detectionCount,
        long trackCount,
        BigDecimal detectionCountDelta,
        BigDecimal avgConfidence,
        int speciesCount,
        TopSpecies topSpecies,
        BigDecimal verifiedRatio,
        long verifiedCount,
        String tz,
        List<TrendPoint> trend
) {

    public record TopSpecies(String species, long count, BigDecimal ratio) {
    }

    public record TrendPoint(LocalDate date, long count) {
    }
}
