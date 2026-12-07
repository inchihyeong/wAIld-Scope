package com.waildscope.backend.domain.gold.dto;

import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;

import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 일별 Gold 지표({@code observed_date})의 조회 기간.
 *
 * <p>★ <b>{@code /stats/summary} 등 기존 통계와 타입도 뜻도 다르다.</b> 저긴 UTC 시각을 받아
 * {@code tz} 로 버킷을 나누지만, Gold 의 {@code observed_date} 는 <b>Core AI 가 이미 KST 로 끊어 놓은
 * 날짜</b>다 (테이블 명세서 2절). 우리가 다시 변환하면 하루가 밀린다 — 그래서 시각이 아니라
 * {@code LocalDate} 로 받고, {@code tz} 파라미터도 두지 않는다.
 *
 * <p>기간은 <b>양끝 포함 {@code [from, to]}</b> 다. 반열림인 감지 통계와 반대인데, 날짜 컬럼에
 * 배타적 상한을 쓰면 "8/1~8/4 조회" 에 8/4 가 빠져 사용자가 하루를 잃는다.
 */
public record GoldDateRange(LocalDate from, LocalDate to) {

    /** Gold 가 날짜를 끊는 기준. 우리가 정한 값이 아니라 Core AI 가 그렇게 만들어 보낸다. */
    private static final ZoneId GOLD_ZONE = ZoneId.of("Asia/Seoul");

    private static final int DEFAULT_DAYS = 7;
    private static final int MAX_DAYS = 366;

    /** 둘 다 생략하면 오늘(KST) 포함 최근 7일. 한쪽만 주면 나머지를 그 기준으로 채운다. */
    public static GoldDateRange of(LocalDate from, LocalDate to) {
        LocalDate resolvedTo = (to != null) ? to : LocalDate.now(GOLD_ZONE);
        LocalDate resolvedFrom = (from != null) ? from : resolvedTo.minusDays(DEFAULT_DAYS - 1L);

        if (resolvedFrom.isAfter(resolvedTo)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "from 은 to 보다 뒤일 수 없습니다.");
        }
        if (resolvedFrom.plusDays(MAX_DAYS - 1L).isBefore(resolvedTo)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "조회 기간은 최대 " + MAX_DAYS + "일입니다.");
        }
        return new GoldDateRange(resolvedFrom, resolvedTo);
    }
}
