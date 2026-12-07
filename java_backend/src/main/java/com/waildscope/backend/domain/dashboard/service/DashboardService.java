package com.waildscope.backend.domain.dashboard.service;

import com.waildscope.backend.domain.dashboard.dto.DashboardResponse;
import com.waildscope.backend.domain.dashboard.mapper.DashboardMapper;
import com.waildscope.backend.domain.team.service.TeamService;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * 홈 지표. 정본은 docs/API_SPEC.md 5.11.
 */
@Service
@RequiredArgsConstructor
public class DashboardService {

    /** 통계 3종과 같은 기본값. 여기만 다르면 "오늘" 의 뜻이 화면마다 갈린다. */
    public static final String DEFAULT_TZ = "Asia/Seoul";

    private final DashboardMapper dashboardMapper;
    private final TeamService teamService;

    public DashboardResponse getDashboard(Long teamId, String tz, Long userId) {
        teamService.requireMember(teamId, userId);

        ZoneId zone = toZone(tz);
        LocalDate today = LocalDate.now(zone);

        return dashboardMapper.findByTeamId(teamId, startOfDayUtc(today, zone),
                startOfDayUtc(today.plusDays(1), zone));
    }

    /**
     * 지역 날짜의 자정을 UTC {@code LocalDateTime} 으로 바꾼다.
     *
     * <p>{@code detected_at} 이 UTC 로 저장돼 있으니 경계도 UTC 여야 한다.
     * KST 로 치면 오늘은 <b>어제 15:00Z ~ 오늘 15:00Z</b> 구간이다.
     *
     * <p>고정 오프셋을 더하지 않고 {@link ZoneId} 로 변환하는 이유는 서머타임 때문이다.
     * 한국은 없지만, 다른 존을 넘겨도 그 존의 실제 자정을 잡는다.
     */
    private static LocalDateTime startOfDayUtc(LocalDate date, ZoneId zone) {
        return date.atStartOfDay(zone)
                .toInstant()
                .atOffset(ZoneOffset.UTC)
                .toLocalDateTime();
    }

    private static ZoneId toZone(String tz) {
        if (tz == null || tz.isBlank()) {
            return ZoneId.of(DEFAULT_TZ);
        }
        try {
            return ZoneId.of(tz.trim());
        } catch (DateTimeException e) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "알 수 없는 타임존입니다: " + tz);
        }
    }
}
