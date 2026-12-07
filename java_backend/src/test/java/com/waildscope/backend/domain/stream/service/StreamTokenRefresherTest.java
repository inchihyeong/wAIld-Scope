package com.waildscope.backend.domain.stream.service;

import com.waildscope.backend.domain.stream.mapper.StreamSessionMapper;
import com.waildscope.backend.domain.stream.mapper.StreamSessionMapper.StaleRobot;
import com.waildscope.backend.global.config.AppProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 입장권 갱신. 틀리면 나는 사고는 둘이다 —
 * <b>안 보내면</b> TTL 이 지나 송출이 끊기고,
 * <b>아무도 안 보는데 보내면</b> 자는 라파를 깨워 배터리·요금이 나간다.
 */
@ExtendWith(MockitoExtension.class)
class StreamTokenRefresherTest {

    @Mock StreamSessionMapper sessionMapper;
    @Mock StreamSessionService streamSessionService;
    @Mock AppProperties appProperties;
    @InjectMocks StreamTokenRefresher refresher;

    @Test
    @DisplayName("★ 아무도 안 보고 있으면 아무것도 안 보낸다 — 자는 라파를 깨우면 안 된다")
    void doesNothingWhenNobodyWatching() {
        given(sessionMapper.findActiveRobots()).willReturn(List.of());

        refresher.refresh();

        verify(streamSessionService, never()).wakeRobot(any());
    }

    @Test
    @DisplayName("송출 중인 로봇마다 새 입장권을 밀어 준다")
    void refreshesEveryActiveRobot() {
        given(sessionMapper.findActiveRobots()).willReturn(List.of(
                new StaleRobot(1L, "robot-001", "JIRI-CAM-01"),
                new StaleRobot(2L, "robot-002", "JIRI-CAM-02")));

        refresher.refresh();

        // ★ deviceId 로 깨운다. robotUid 를 넘기면 라파가 구독하지 않는 토픽으로 나가
        //   로그엔 성공이 찍히고 로봇은 반응하지 않는다.
        verify(streamSessionService).wakeRobot("JIRI-CAM-01");
        verify(streamSessionService).wakeRobot("JIRI-CAM-02");
        verify(streamSessionService, never()).wakeRobot("robot-001");
    }
}
