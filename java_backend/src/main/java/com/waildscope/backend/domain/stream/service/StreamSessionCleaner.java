package com.waildscope.backend.domain.stream.service;

import com.waildscope.backend.domain.stream.mapper.StreamSessionMapper;
import com.waildscope.backend.domain.stream.mapper.StreamSessionMapper.StaleRobot;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * keepalive 가 끊긴 시청 세션 정리.
 *
 * <p><b>이게 없으면 브라우저를 강제 종료했을 때 로봇이 영영 송출한다.</b>
 * {@code DELETE /stream-sessions} 가 오지 않으므로 행은 "시청 중"으로 남고,
 * 마지막 시청자가 빠졌다는 판정이 영원히 성립하지 않아 STOP 이 안 나간다 —
 * 배터리가 깎이고 LTE 요금과 LiveKit 대역폭이 계속 나간다.
 *
 * <p>LiveKit webhook({@code participant_left})이 붙으면 대부분 즉시 정리되지만
 * <b>이 스케줄러를 없애지는 않는다.</b> webhook 은 네트워크로 오는 신호라
 * 유실되거나 서버 재시작 중에 놓칠 수 있다 — 마지막 방어선은 서버가 스스로 도는 쪽이어야 한다.
 * 워치독과 같은 발상이다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StreamSessionCleaner {

    /** 스케줄러가 닫은 세션. 사용자가 닫은 것(USER_END)과 구분해야 원인을 나중에 알 수 있다. */
    private static final String REASON_TIMEOUT = "TIMEOUT";

    private final StreamSessionMapper sessionMapper;
    private final StreamSessionService streamSessionService;

    /**
     * 만료 판정이 60초라 30초 주기면 최대 90초 안에 정리된다.
     *
     * <p>주기를 더 줄이지 않는 이유: 이건 <b>안전장치가 아니라 비용 절감</b>이다.
     * 조종 세션의 5초 정리(로봇이 잠기는 문제)와 달리, 여기서 늦어져 생기는 손해는
     * 몇십 초치 대역폭뿐이다. 빈 쿼리를 더 자주 돌릴 이유가 없다.
     */
    @Scheduled(fixedDelay = 30_000)
    @Transactional
    public void cleanUp() {
        List<StaleRobot> stale = sessionMapper.findStaleRobots();
        if (stale.isEmpty()) {
            return;
        }

        int closed = sessionMapper.endStale(REASON_TIMEOUT);
        log.info("만료된 시청 세션 정리: {}건, 로봇 {}대", closed, stale.size());

        // 닫은 뒤에 센다. 남은 시청자가 없는 로봇만 재운다 —
        // 같은 로봇을 다른 사람이 정상적으로 보고 있으면 STOP 이 나가면 안 된다.
        stale.forEach(robot ->
                streamSessionService.stopIfNobodyWatching(robot.robotId(), robot.deviceId()));
    }
}
