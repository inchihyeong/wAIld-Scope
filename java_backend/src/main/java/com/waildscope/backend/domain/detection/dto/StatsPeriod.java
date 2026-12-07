package com.waildscope.backend.domain.detection.dto;

import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * 통계 3종({@code /stats/summary} · {@code /stats/hourly} · {@code /stats/species})의
 * 공통 조회 조건. 정본은 docs/API_SPEC.md 0.5.
 *
 * <p><b>기간은 반열림 {@code [from, to)}</b> 이고 UTC 다. 생략하면 최근 7일, 366일을 넘으면 400.
 *
 * <p><b>{@code tz} 는 이름이 아니라 고정 오프셋으로 바꿔서 SQL 에 넘긴다.</b>
 * {@code CONVERT_TZ(t, '+00:00', 'Asia/Seoul')} 처럼 존 이름을 쓰면 {@code mysql.time_zone_*}
 * 테이블이 적재돼 있어야 하는데, <b>없으면 에러가 아니라 조용히 NULL 이 된다.</b>
 * 로컬에선 통과한 쿼리가 배포 환경에서 빈 그래프가 되는 쪽이 훨씬 위험해서
 * 존 해석을 자바에서 끝내고 DB 에는 {@code '+09:00'} 만 넘긴다 (docs/0729review.md 1-6).
 *
 * <p>DST 가 있는 존이면 기간 중간에 오프셋이 바뀔 수 있으나, 여기서는 <b>조회 시점의 오프셋
 * 하나</b>로 기간 전체를 묶는다. 기본값인 한국은 서머타임이 없어 차이가 없다.
 *
 * @param tzOffset {@code CONVERT_TZ} 에 그대로 들어가는 {@code "+09:00"} 형태.
 *                 바인딩 파라미터({@code #{}})로 넘어가므로 인젝션 여지는 없다.
 * @param species  종 필터. {@code /stats/hourly} 만 쓰고 나머지는 {@code null}.
 */
public record StatsPeriod(
        Long teamId,
        LocalDateTime from,
        LocalDateTime to,
        String tz,
        String tzOffset,
        String species
) {

    public static final String DEFAULT_TZ = "Asia/Seoul";

    private static final int DEFAULT_DAYS = 7;
    private static final Duration MAX_LENGTH = Duration.ofDays(366);

    public static StatsPeriod of(Long teamId, LocalDateTime from, LocalDateTime to,
                                 String tz, String species) {
        String zoneId = (tz == null || tz.isBlank()) ? DEFAULT_TZ : tz.trim();
        String offset = toSqlOffset(zoneId);

        LocalDateTime resolvedTo = (to != null)
                ? to
                : LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        LocalDateTime resolvedFrom = (from != null) ? from : resolvedTo.minusDays(DEFAULT_DAYS);

        if (!resolvedFrom.isBefore(resolvedTo)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "from 은 to 보다 앞서야 합니다.");
        }
        if (Duration.between(resolvedFrom, resolvedTo).compareTo(MAX_LENGTH) > 0) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "조회 기간은 최대 " + MAX_LENGTH.toDays() + "일입니다.");
        }

        return new StatsPeriod(teamId, resolvedFrom, resolvedTo, zoneId, offset, species);
    }

    /**
     * 증감률·비교 계열의 비교군 — <b>직전 동일 길이 기간</b>.
     * {@code 10/01~10/08} 이면 {@code 09/24~10/01} 이다. 카드①의 증감률과
     * {@code /stats/hourly} 의 비교 계열이 같은 구간을 봐야 두 숫자를 연결해 읽을 수 있다.
     */
    public StatsPeriod previous() {
        Duration length = Duration.between(from, to);
        return new StatsPeriod(teamId, from.minus(length), from, tz, tzOffset, species);
    }

    /**
     * {@code trend} 가 채워야 할 날짜 버킷 전체 ({@code tz} 기준 지역 날짜).
     *
     * <p>데이터가 없는 날도 {@code count: 0} 으로 내보내야 해서 목록이 먼저 필요하다.
     * 빠뜨리면 스파크라인에서 그 날이 통째로 사라져 추세가 왜곡된다.
     */
    public List<LocalDate> localDates() {
        ZoneOffset offset = ZoneOffset.of(tzOffset);
        // to 는 배타적이라 그대로 변환하면 데이터가 들어갈 수 없는 날이 하나 더 붙는다.
        LocalDate last = toLocalDate(to.minusSeconds(1), offset);

        List<LocalDate> dates = new ArrayList<>();
        for (LocalDate date = toLocalDate(from, offset); !date.isAfter(last); date = date.plusDays(1)) {
            dates.add(date);
        }
        return dates;
    }

    private static LocalDate toLocalDate(LocalDateTime utc, ZoneOffset offset) {
        return utc.plusSeconds(offset.getTotalSeconds()).toLocalDate();
    }

    private static String toSqlOffset(String zoneId) {
        ZoneOffset offset;
        try {
            offset = ZoneId.of(zoneId).getRules().getOffset(Instant.now());
        } catch (DateTimeException e) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "알 수 없는 타임존입니다: " + zoneId);
        }
        // UTC 의 getId() 는 "Z" 인데 CONVERT_TZ 가 받지 못한다.
        return ZoneOffset.UTC.equals(offset) ? "+00:00" : offset.getId();
    }
}
