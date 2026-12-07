package com.waildscope.backend.domain.robot.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 로봇 목록 항목 (API_SPEC 4.1). 대시보드의 핵심 응답이다.
 *
 * <p>{@code occupiedBy} 가 UI 분기의 기준이다 — null 이면 `조종` 버튼,
 * 값이 있으면 `{이름} 조종 중` 배지. {@code occupiedByMe} 가 따로 있는 이유는
 * <b>앱을 껐다 켰을 때 자기 세션으로 복귀시키기 위해서</b>다. 이게 없으면 본인이
 * 잡고 있는 로봇이 "타인 조종 중"으로 보여 자기 로봇을 못 만진다.
 *
 * <p>{@code lat}/{@code lng} 는 null 일 수 있다 — 등록 후 한 번도 GPS 를 못 받은 로봇이다.
 * <b>0,0 으로 채워 보내지 않는다.</b> 지도에 아프리카 기니만 앞바다 마커가 찍힌다.
 */
public record RobotSummaryResponse(
        Long id,
        String robotUid,
        String name,
        Integer batteryLevel,
        BigDecimal lat,
        BigDecimal lng,
        LocalDateTime lastSeenAt,
        String occupiedBy,
        boolean occupiedByMe
) {}
