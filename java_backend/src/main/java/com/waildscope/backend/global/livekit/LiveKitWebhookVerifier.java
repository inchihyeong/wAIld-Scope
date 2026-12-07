package com.waildscope.backend.global.livekit;

import com.waildscope.backend.global.config.AppProperties;
import io.livekit.server.WebhookReceiver;
import livekit.LivekitWebhook.WebhookEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * LiveKit Cloud 가 보내는 webhook 의 서명 검증.
 *
 * <p><b>이 경로는 인터넷에 열려 있다.</b> LiveKit 이 우리 서버를 호출해야 하므로 막을 수 없고,
 * 그래서 <b>본문을 믿기 전에 반드시 서명을 확인해야 한다</b> — 검증이 없으면 누구나
 * {@code participant_left} 를 흉내내 남의 시청 세션을 끊고 로봇 송출을 멈출 수 있다.
 *
 * <p>서명은 {@code Authorization} 헤더의 JWT 이고 본문 해시가 그 안에 들어 있다.
 * 우리 API 시크릿으로만 만들 수 있으므로 <b>본문을 한 글자만 바꿔도 검증이 깨진다.</b>
 *
 * <p>★ <b>원문 문자열을 그대로 넘겨야 한다.</b> 역직렬화했다가 다시 만든 JSON 은
 * 공백·키 순서가 달라져 해시가 안 맞는다. 컨트롤러가 {@code String} 으로 받는 이유다.
 */
@Slf4j
@Component
public class LiveKitWebhookVerifier {

    private final WebhookReceiver receiver;

    public LiveKitWebhookVerifier(AppProperties props) {
        AppProperties.LiveKit livekit = props.livekit();
        boolean configured = isNotBlank(livekit.apiKey()) && isNotBlank(livekit.apiSecret());

        // 설정이 없으면 검증기를 만들지 않는다. 기동은 막지 않되(다른 API 는 돌아야 한다)
        // 검증할 수 없는 요청을 통과시키지도 않는다 — 열린 경로의 기본값은 "닫힘" 이어야 한다.
        this.receiver = configured
                ? new WebhookReceiver(livekit.apiKey(), livekit.apiSecret())
                : null;
        if (!configured) {
            log.warn("LiveKit 설정이 비어 있다. webhook 은 전부 거부된다.");
        }
    }

    /**
     * 검증에 성공한 이벤트만 돌려준다. 서명이 틀리면 {@code Optional.empty()}.
     *
     * <p>예외를 밖으로 던지지 않는 이유: 실패를 구분해 봐야 호출자가 할 일이 같고,
     * <b>위조 시도의 상세를 응답으로 알려 줄 이유가 없다.</b>
     */
    public Optional<WebhookEvent> verify(String body, String authHeader) {
        if (receiver == null || body == null || authHeader == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(receiver.receive(body, authHeader));
        } catch (Exception e) {
            log.warn("LiveKit webhook 서명 검증 실패: {}", e.getMessage());
            return Optional.empty();
        }
    }

    private static boolean isNotBlank(String value) {
        return value != null && !value.isBlank();
    }
}
