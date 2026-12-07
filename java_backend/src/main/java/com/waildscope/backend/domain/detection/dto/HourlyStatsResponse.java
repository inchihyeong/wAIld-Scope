package com.waildscope.backend.domain.detection.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * 시간대별 분포. 정본은 docs/API_SPEC.md 5.6.
 *
 * <p><b>{@code items} 는 항상 24개다.</b> 0건인 시각을 생략하면 그 시각이 그래프에서
 * 사라져 야행성 패턴이 왜곡된다.
 *
 * <p><b>{@code tz} 기준으로 묶는다.</b> UTC 로 묶으면 KST 그래프가 9시간 밀려서
 * "새벽에 몰린 패턴" 이 오전으로 보인다.
 *
 * <p><b>4시간 눈금 같은 묶음은 만들지 않는다.</b> 서버가 미리 묶으면 되돌릴 수 없다.
 */
public record HourlyStatsResponse(String tz, List<HourBucket> items) {

    /**
     * @param compareCount 직전 동일 길이 기간의 건수. {@code compare=false} 면
     *                     <b>필드 자체가 응답에서 빠진다</b> — {@code null} 로 남겨두면
     *                     프론트가 "비교군은 있는데 0건" 과 구분할 수 없다.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record HourBucket(int hour, long count, Long compareCount) {
    }
}
