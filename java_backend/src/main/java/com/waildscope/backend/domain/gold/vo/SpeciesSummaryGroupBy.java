package com.waildscope.backend.domain.gold.vo;

import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;

/**
 * {@code GET /stats/species-summary} 의 집계 축. 핸드오프 2.1 이 요구한 세 가지다.
 *
 * <p><b>enum 으로 두는 것이 곧 화이트리스트다.</b> 이 값이 XML 의 {@code <choose>} 를 고르고
 * 그 안에 {@code GROUP BY} 컬럼 이름이 리터럴로 박혀 있다 — 문자열을 그대로 SQL 에 꽂으면
 * 인젝션이다. 프론트가 보낸 값은 {@link #from} 을 거치지 않고는 SQL 근처에도 못 간다.
 *
 * <p>고르지 않은 축은 응답에서 {@code null} 이다. 예를 들어 {@code SPECIES} 로 묶으면
 * {@code date} 와 {@code deviceId} 가 {@code null} 로 나간다 — 기간 전체를 합친 값이라
 * 특정 날짜·장치를 가리킬 수 없기 때문이다.
 */
public enum SpeciesSummaryGroupBy {

    /** 일자별 추세. 종·장치를 합친다. */
    DATE,
    /** <b>기본값.</b> 종별 그리드·도넛. 기간 전체를 종 하나로 합친다. */
    SPECIES,
    /** 장치(로봇)별 비교. */
    DEVICE;

    public static SpeciesSummaryGroupBy from(String value) {
        if (value == null || value.isBlank()) {
            return SPECIES;
        }
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "groupBy 는 date · species · device 중 하나여야 합니다: " + value);
        }
    }
}
