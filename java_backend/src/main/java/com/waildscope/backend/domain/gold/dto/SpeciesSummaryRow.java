package com.waildscope.backend.domain.gold.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * {@code GET /stats/species-summary} 한 줄. 원본은 Gold {@code daily_species_metrics}.
 *
 * <p>★ <b>{@code averageSpeciesConfidence} 를 저장된 {@code average_*} 컬럼에서 가져오지 않는다.</b>
 * 그 값은 <b>행 하나 안에서만</b> 유효한 평균이라, 여러 행을 묶을 때 {@code AVG(average_*)} 를 쓰면
 * 관측 300건짜리 행과 1건짜리 행이 같은 무게로 들어가 <b>숫자가 조용히 틀린다.</b>
 * {@code SUM(sum) / NULLIF(SUM(count), 0)} 으로 다시 계산한다 (Gold 계약 6절 · 테이블 명세서 2절).
 *
 * <p>표본이 0이면 {@code null} 이다. 0.0 으로 떨어뜨리면 "신뢰도가 0인 관측" 으로 읽혀
 * 저신뢰 구간 필터에 걸린다.
 *
 * @param date      {@code groupBy=date} 일 때만 채워진다. <b>KST 발생일</b>이다 (UTC 아님)
 * @param species   {@code groupBy=species} 일 때만 채워진다
 * @param deviceId  {@code groupBy=device} 일 때만 채워진다
 * @param robotUid  위와 같다. 프론트는 {@code robotUid} 로 화면을 잇고 {@code deviceId} 는 표시용이다
 * @param observationCount 관측 수. 트랙 수가 아니다 — Gold 가 {@code encounter} 단위로 이미 묶었다
 * @param matchedCount     개체 식별 결과별 관측 수. 셋을 더하면 {@code observationCount} 다
 */
public record SpeciesSummaryRow(
        LocalDate date,
        String species,
        String deviceId,
        String robotUid,
        long observationCount,
        BigDecimal averageSpeciesConfidence,
        BigDecimal averageIdentitySimilarity,
        long matchedCount,
        long newCount,
        long uncertainCount
) {
}
