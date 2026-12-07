package com.waildscope.backend.domain.stream.service;

import com.waildscope.backend.domain.stream.mapper.StreamSessionMapper;
import com.waildscope.backend.domain.stream.mapper.StreamSessionMapper.StaleRobot;
import com.waildscope.backend.global.config.AppProperties;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 송출 중인 로봇에 LiveKit 입장권을 다시 밀어 준다.
 *
 * <p><b>왜 서버가 밀어야 하나</b>: 2026-08-03 부터 입장권이 MQTT {@code START} 페이로드에
 * 실려 나간다. 예전엔 라파가 HTTP 로 직접 받아 갔지만 <b>계약서에 우리 서버 주소가 없어서
 * 라파가 부를 대상이 없었다.</b> 라파가 MQTT 만 알면 되도록 바꾼 대신,
 * <b>만료 갱신 책임이 서버로 넘어왔다.</b>
 *
 * <p><b>덤으로 얻은 것</b>: 라파가 중간에 재부팅돼도 다음 주기에 새 START 가 오므로
 * <b>스스로 복구된다.</b> 예전 방식이었다면 라파가 다시 요청하기 전까지 영상이 안 나왔다.
 *
 * <p>⚠️ <b>라파는 START 를 받을 때마다 토큰을 갱신해야 한다.</b> "이미 송출 중이면 무시" 로
 * 구현하면 갱신 토큰이 버려져 TTL 이 지난 뒤 재접속에 실패한다 — 이미 붙어 있으면
 * <b>연결은 유지하되 토큰만 새로 저장</b>하는 게 맞다 (LIVEKIT_SYNC.md 5장).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StreamTokenRefresher {

    /**
     * 갱신 주기 10분.
     *
     * <p>TTL(기본 1시간)보다 훨씬 짧게 잡은 이유는 만료 방지보다 <b>라파 재부팅 복구</b> 때문이다.
     * 주기가 곧 최대 복구 시간이다. 발행 비용은 로봇당 MQTT 1건이라 무시할 만하고,
     * 토큰 생성은 네트워크 없이 로컬 HMAC 서명이다.
     */
    private static final long REFRESH_INTERVAL_MS = 600_000L;

    private final StreamSessionMapper sessionMapper;
    private final StreamSessionService streamSessionService;
    private final AppProperties appProperties;

    /**
     * 설정이 어긋나면 <b>기동할 때</b> 알려준다.
     *
     * <p>TTL 이 갱신 주기보다 짧으면 갱신이 도착하기 전에 토큰이 죽는다 —
     * 증상은 "한동안 잘 나오다가 갑자기 끊긴다" 라 원인을 찾기 어렵다.
     */
    @PostConstruct
    void checkTtlMargin() {
        long ttlMs = appProperties.livekit().deviceTokenTtlSeconds() * 1000L;
        if (ttlMs <= REFRESH_INTERVAL_MS * 2) {
            log.warn("장치 토큰 TTL({}초)이 갱신 주기({}초)에 비해 짧다. "
                            + "갱신이 도착하기 전에 만료돼 송출이 끊길 수 있다.",
                    appProperties.livekit().deviceTokenTtlSeconds(), REFRESH_INTERVAL_MS / 1000);
        }
    }

    /**
     * 살아 있는 시청 세션이 있는 로봇에만 보낸다.
     *
     * <p><b>아무도 안 보고 있으면 아무것도 안 한다</b> — 자고 있는 라파를 깨우면
     * 배터리·대역폭이 그대로 나간다. 그게 애초에 START/STOP 을 두는 이유다.
     */
    @Scheduled(fixedDelay = REFRESH_INTERVAL_MS)
    public void refresh() {
        List<StaleRobot> active = sessionMapper.findActiveRobots();
        if (active.isEmpty()) {
            return;
        }

        active.forEach(robot -> streamSessionService.wakeRobot(robot.deviceId()));
        log.info("송출 중인 로봇에 입장권 갱신: {}대", active.size());
    }
}
