package com.waildscope.backend.domain.detection.dto;

import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 기간·타임존 해석은 틀려도 예외가 나지 않고 <b>숫자만 조용히 틀려진다.</b>
 * 그래서 경계값을 직접 못 박는다 — 366일 상한, 반열림 경계, tz→오프셋 변환.
 */
class StatsPeriodTest {

    private static final Long TEAM_ID = 4L;

    private static LocalDateTime utc(String value) {
        return LocalDateTime.parse(value);
    }

    private static StatsPeriod of(LocalDateTime from, LocalDateTime to) {
        return StatsPeriod.of(TEAM_ID, from, to, null, null);
    }

    @Test
    @DisplayName("기간을 생략하면 최근 7일이다")
    void defaultsToLastSevenDays() {
        StatsPeriod period = of(null, null);

        assertThat(period.from()).isEqualTo(period.to().minusDays(7));
        assertThat(period.tz()).isEqualTo(StatsPeriod.DEFAULT_TZ);
    }

    @Test
    @DisplayName("to 만 주면 그 시점 기준 7일 전부터다")
    void fillsFromWhenOnlyToGiven() {
        StatsPeriod period = of(null, utc("2026-07-30T00:00:00"));

        assertThat(period.from()).isEqualTo(utc("2026-07-23T00:00:00"));
    }

    @Test
    @DisplayName("Asia/Seoul 은 +09:00 으로 바뀐다 — 존 이름을 DB 로 넘기지 않는다")
    void resolvesZoneToFixedOffset() {
        StatsPeriod seoul = StatsPeriod.of(TEAM_ID, null, null, "Asia/Seoul", null);
        StatsPeriod utc = StatsPeriod.of(TEAM_ID, null, null, "UTC", null);

        assertThat(seoul.tzOffset()).isEqualTo("+09:00");
        // getId() 는 "Z" 를 주는데 CONVERT_TZ 가 못 받는다.
        assertThat(utc.tzOffset()).isEqualTo("+00:00");
    }

    @Test
    @DisplayName("알 수 없는 타임존은 400 이다")
    void rejectsUnknownZone() {
        assertThatThrownBy(() -> StatsPeriod.of(TEAM_ID, null, null, "Mars/Olympus", null))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);
    }

    @Test
    @DisplayName("366일까지 허용하고 1초라도 넘으면 400 이다")
    void capsPeriodAt366Days() {
        LocalDateTime from = utc("2025-01-01T00:00:00");

        assertThat(of(from, from.plusDays(366))).isNotNull();

        assertThatThrownBy(() -> of(from, from.plusDays(366).plusSeconds(1)))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);
    }

    @Test
    @DisplayName("from 이 to 보다 뒤거나 같으면 400 이다")
    void rejectsEmptyRange() {
        LocalDateTime at = utc("2026-07-30T00:00:00");

        assertThatThrownBy(() -> of(at, at))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> of(at.plusDays(1), at))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("직전 기간은 같은 길이로 바로 앞에 붙는다")
    void previousIsSameLengthImmediatelyBefore() {
        StatsPeriod period = of(utc("2026-10-01T00:00:00"), utc("2026-10-08T00:00:00"));

        StatsPeriod previous = period.previous();

        assertThat(previous.from()).isEqualTo(utc("2026-09-24T00:00:00"));
        assertThat(previous.to()).isEqualTo(utc("2026-10-01T00:00:00"));
        assertThat(previous.tzOffset()).isEqualTo(period.tzOffset());
    }

    /** 종 필터가 비교군에서 빠지면 "선택 기간은 고라니, 직전 기간은 전체" 가 된다. */
    @Test
    @DisplayName("직전 기간도 같은 종 필터를 유지한다")
    void previousKeepsSpeciesFilter() {
        StatsPeriod period = StatsPeriod.of(TEAM_ID, null, null, null, "water_deer");

        assertThat(period.previous().species()).isEqualTo("water_deer");
    }

    @Test
    @DisplayName("날짜 버킷은 UTC 가 아니라 tz 기준으로 끊는다")
    void bucketsDatesInLocalZone() {
        // KST 로는 10/01 09:00 ~ 10/03 08:59:59 → 10/01, 10/02, 10/03
        StatsPeriod period = of(utc("2026-10-01T00:00:00"), utc("2026-10-03T00:00:00"));

        assertThat(period.localDates()).containsExactly(
                LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 2),
                LocalDate.of(2026, 10, 3));
    }

    /** to 는 배타적이다. 그대로 변환하면 데이터가 들어갈 수 없는 날이 하나 더 붙는다. */
    @Test
    @DisplayName("경계에 딱 맞는 기간은 마지막 날을 더 만들지 않는다")
    void doesNotAddBucketForExclusiveEnd() {
        // KST 자정 경계: 09/30 15:00Z = 10/01 00:00 KST
        StatsPeriod period = of(utc("2026-09-30T15:00:00"), utc("2026-10-02T15:00:00"));

        assertThat(period.localDates()).containsExactly(
                LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 2));
    }
}
