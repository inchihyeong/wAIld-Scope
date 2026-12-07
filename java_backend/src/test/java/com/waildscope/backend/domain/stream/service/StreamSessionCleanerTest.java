package com.waildscope.backend.domain.stream.service;

import com.waildscope.backend.domain.stream.mapper.StreamSessionMapper;
import com.waildscope.backend.domain.stream.mapper.StreamSessionMapper.StaleRobot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 브라우저 강제 종료 대응. 이게 안 돌면 로봇이 영영 송출한다 —
 * 에러도 안 나고 화면상으로도 정상이라 요금 고지서로만 드러난다.
 */
@ExtendWith(MockitoExtension.class)
class StreamSessionCleanerTest {

    @Mock StreamSessionMapper sessionMapper;
    @Mock StreamSessionService streamSessionService;
    @InjectMocks StreamSessionCleaner cleaner;

    @Test
    @DisplayName("정리할 게 없으면 아무 일도 하지 않는다 — 30초마다 도는 쿼리다")
    void skipsWhenNothingStale() {
        given(sessionMapper.findStaleRobots()).willReturn(List.of());

        cleaner.cleanUp();

        verify(sessionMapper, never()).endStale(anyString());
        verify(streamSessionService, never()).stopIfNobodyWatching(any(), any());
    }

    @Test
    @DisplayName("세션을 닫은 뒤에 STOP 을 판정한다 — 먼저 세면 좀비가 시청자로 잡혀 STOP 이 안 나간다")
    void closesBeforeDecidingStop() {
        given(sessionMapper.findStaleRobots()).willReturn(List.of(new StaleRobot(7L, "robot-001", "JIRI-CAM-01")));

        cleaner.cleanUp();

        InOrder order = Mockito.inOrder(sessionMapper, streamSessionService);
        order.verify(sessionMapper).endStale("TIMEOUT");
        order.verify(streamSessionService).stopIfNobodyWatching(7L, "JIRI-CAM-01");
    }

    @Test
    @DisplayName("정리 대상이 있던 로봇만 확인한다 — 전체 로봇을 훑지 않는다")
    void onlyChecksAffectedRobots() {
        given(sessionMapper.findStaleRobots()).willReturn(List.of(
                new StaleRobot(7L, "robot-001", "JIRI-CAM-01"),
                new StaleRobot(9L, "robot-003", "JIRI-CAM-03")));

        cleaner.cleanUp();

        verify(streamSessionService).stopIfNobodyWatching(7L, "JIRI-CAM-01");
        verify(streamSessionService).stopIfNobodyWatching(9L, "JIRI-CAM-03");
    }
}
