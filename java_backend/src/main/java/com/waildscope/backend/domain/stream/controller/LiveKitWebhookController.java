package com.waildscope.backend.domain.stream.controller;

import com.waildscope.backend.domain.stream.service.StreamSessionService;
import com.waildscope.backend.global.livekit.LiveKitWebhookVerifier;
import livekit.LivekitWebhook.WebhookEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Optional;

/**
 * LiveKit Cloud webhook 수신. 정본은 docs/LIVEKIT_SYNC.md 3.2.
 *
 * <p><b>브라우저를 강제 종료하면 {@code DELETE /stream-sessions} 가 오지 않는다.</b>
 * 그러면 세션이 살아 있는 것으로 보여 라파가 계속 송출하는데, LiveKit 은 참가자가 사라진 걸
 * 몇 초 안에 알고 알려준다. 그걸 받아 세션을 즉시 닫는다.
 *
 * <p>★ <b>{@code StreamSessionCleaner} 를 대체하지 않는다.</b> webhook 은 네트워크로 오는
 * 신호라 유실되거나 서버 재시작 중에 놓칠 수 있다. 스케줄러가 최종 방어선으로 남아야 한다 —
 * 상위가 죽어도 하위가 스스로 멈춘다는, 워치독과 같은 발상이다.
 *
 * <p>인증이 다른 경로들과 또 다르다. 유저 JWT 도 내부 API Key 도 아니고
 * <b>LiveKit 이 우리 시크릿으로 서명한 JWT</b> 다 ({@link LiveKitWebhookVerifier}).
 */
@Slf4j
@RestController
@RequestMapping("/internal/v1/livekit/webhook")
@RequiredArgsConstructor
public class LiveKitWebhookController {

    /** 참가자가 룸에서 나갔다. 우리가 관심 있는 유일한 이벤트다. */
    private static final String PARTICIPANT_LEFT = "participant_left";

    private final LiveKitWebhookVerifier verifier;
    private final StreamSessionService streamSessionService;

    /**
     * webhook 수신.
     *
     * <p>★ <b>본문을 {@code String} 으로 받는다.</b> 서명이 원문 해시라서
     * 객체로 역직렬화했다가 다시 만들면 공백·키 순서가 달라져 검증이 깨진다.
     *
     * <p>서명이 확인된 요청은 <b>내용과 무관하게 200 을 준다.</b> 모르는 이벤트에 에러를 주면
     * LiveKit 이 재시도 큐에 쌓아 두고 계속 두드린다 — 우리가 안 쓰는 이벤트가 대부분이다.
     */
    @PostMapping
    public ResponseEntity<Void> receive(
            @RequestBody String body,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {

        Optional<WebhookEvent> verified = verifier.verify(body, authorization);
        if (verified.isEmpty()) {
            // 서명이 없거나 틀렸다. 위조 시도일 수 있으므로 본문을 신뢰하지 않고 그대로 끊는다.
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        WebhookEvent event = verified.get();
        if (PARTICIPANT_LEFT.equals(event.getEvent()) && event.hasRoom() && event.hasParticipant()) {
            // 룸 이름이 곧 deviceId 다 (2026-08-04, robotUid 에서 변경).
            String room = event.getRoom().getName();
            String identity = event.getParticipant().getIdentity();
            log.info("LiveKit 참가자 퇴장: room={}, identity={}", room, identity);
            streamSessionService.endByParticipant(room, identity);
        }
        return ResponseEntity.ok().build();
    }
}
