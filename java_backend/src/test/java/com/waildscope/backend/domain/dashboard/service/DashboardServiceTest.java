package com.waildscope.backend.domain.dashboard.service;

import com.waildscope.backend.domain.dashboard.dto.DashboardResponse;
import com.waildscope.backend.domain.dashboard.mapper.DashboardMapper;
import com.waildscope.backend.domain.team.service.TeamService;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * <b>"오늘" 의 경계가 핵심이다.</b> UTC 로 끊으면 한국 시각 오전 9시에 날짜가 바뀌어
 * 아침마다 "오늘 몇 건" 이 틀린다 — 예외가 나는 게 아니라 숫자만 조용히 어긋난다.
 */
@ExtendWith(MockitoExtension.class)
class DashboardServiceTest {

    private static final Long TEAM_ID = 4L;
    private static final Long USER_ID = 11L;

    @Mock DashboardMapper dashboardMapper;
    @Mock TeamService teamService;
    @InjectMocks DashboardService service;

    private static DashboardResponse anyResult() {
        return new DashboardResponse(3, 47, 6, 12, 8, 31);
    }

    /** 캡처한 구간이 "그 타임존의 오늘 자정 ~ 내일 자정" 인지 본다. */
    private LocalDateTime[] captureRange() {
        ArgumentCaptor<LocalDateTime> from = ArgumentCaptor.forClass(LocalDateTime.class);
        ArgumentCaptor<LocalDateTime> to = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(dashboardMapper).findByTeamId(eq(TEAM_ID), from.capture(), to.capture());
        return new LocalDateTime[]{from.getValue(), to.getValue()};
    }

    @Test
    @DisplayName("기본은 KST 기준 오늘이다 — UTC 로 끊지 않는다")
    void defaultsToKstDay() {
        given(dashboardMapper.findByTeamId(any(), any(), any())).willReturn(anyResult());

        service.getDashboard(TEAM_ID, null, USER_ID);

        LocalDateTime[] range = captureRange();
        LocalDateTime expectedFrom = LocalDate.now(ZoneId.of("Asia/Seoul"))
                .atStartOfDay(ZoneId.of("Asia/Seoul"))
                .toInstant().atOffset(ZoneOffset.UTC).toLocalDateTime();

        assertThat(range[0]).isEqualTo(expectedFrom);
        // KST 자정은 UTC 15:00 이다. UTC 로 끊었다면 00:00 이 나온다.
        assertThat(range[0].getHour()).isEqualTo(15);
    }

    @Test
    @DisplayName("구간은 정확히 하루이고 반열림이다")
    void rangeIsExactlyOneDay() {
        given(dashboardMapper.findByTeamId(any(), any(), any())).willReturn(anyResult());

        service.getDashboard(TEAM_ID, null, USER_ID);

        LocalDateTime[] range = captureRange();
        assertThat(Duration.between(range[0], range[1])).isEqualTo(Duration.ofDays(1));
    }

    @Test
    @DisplayName("tz 를 주면 그 타임존의 하루를 쓴다")
    void honoursRequestedZone() {
        given(dashboardMapper.findByTeamId(any(), any(), any())).willReturn(anyResult());

        service.getDashboard(TEAM_ID, "UTC", USER_ID);

        LocalDateTime[] range = captureRange();
        assertThat(range[0].getHour()).isZero();
    }

    @Test
    @DisplayName("알 수 없는 타임존은 400 이다")
    void rejectsUnknownZone() {
        assertThatThrownBy(() -> service.getDashboard(TEAM_ID, "Mars/Olympus", USER_ID))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT);

        verify(dashboardMapper, never()).findByTeamId(any(), any(), any());
    }

    /** 홈은 로그인 직후 첫 화면이라 여기가 뚫리면 남의 팀 규모가 그대로 드러난다. */
    @Test
    @DisplayName("팀원이 아니면 조회하지 않는다")
    void blocksNonMember() {
        willThrow(new BusinessException(ErrorCode.FORBIDDEN_TEAM, "소속 팀이 아닙니다."))
                .given(teamService).requireMember(TEAM_ID, USER_ID);

        assertThatThrownBy(() -> service.getDashboard(TEAM_ID, null, USER_ID))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN_TEAM);

        verify(dashboardMapper, never()).findByTeamId(any(), any(), any());
    }
}
