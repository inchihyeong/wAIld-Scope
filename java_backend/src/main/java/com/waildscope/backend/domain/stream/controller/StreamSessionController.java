package com.waildscope.backend.domain.stream.controller;

import com.waildscope.backend.domain.stream.dto.StreamSessionResponse;
import com.waildscope.backend.domain.stream.service.StreamSessionService;
import com.waildscope.backend.global.common.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 영상 시청 세션. 정본은 docs/LIVEKIT_SYNC.md 4.2.
 *
 * <p>프론트는 여기서 받은 토큰으로 LiveKit 에 붙는다.
 * <b>토큰을 받자마자 영상이 나온다고 가정하면 안 된다</b> — 라파가 MQTT START 를 받고
 * 접속하는 데 2~5초가 걸리므로 {@code participant_connected({uid}-drive)} 를 기다려야 한다.
 */
@RestController
@RequestMapping("/api/v1/robots/{robotUid}/stream-sessions")
@RequiredArgsConstructor
public class StreamSessionController {

    private final StreamSessionService streamSessionService;

    /** 시청 시작. 첫 시청자면 MQTT START 로 라파를 깨운다. */
    @PostMapping
    public ApiResponse<StreamSessionResponse> start(@AuthenticationPrincipal Long userId,
                                                    @PathVariable String robotUid) {
        return ApiResponse.success(streamSessionService.startOrRenew(robotUid, userId));
    }

    /**
     * 세션 유지 + 토큰 재발급. 시작과 같은 동작이다.
     *
     * <p>경로를 나눠 둔 이유는 <b>호출 주기가 다르기 때문</b>이다. keepalive 는 짧게(30초),
     * 토큰 TTL 은 그보다 길다 — 둘을 한 값으로 묶으면 탭을 강제 종료했을 때
     * TTL 만큼 세션이 살아 있는 것으로 보여 라파가 그동안 계속 송출한다
     * (LIVEKIT_SYNC.md 10장 미결 3번). 주기는 프론트와 확정할 것.
     */
    @PostMapping("/keepalive")
    public ApiResponse<StreamSessionResponse> keepalive(@AuthenticationPrincipal Long userId,
                                                        @PathVariable String robotUid) {
        return ApiResponse.success(streamSessionService.startOrRenew(robotUid, userId));
    }

    /** 시청 종료. 마지막 시청자면 MQTT STOP 으로 라파를 재운다. 멱등하다. */
    @DeleteMapping
    public ApiResponse<Void> end(@AuthenticationPrincipal Long userId,
                                 @PathVariable String robotUid) {
        streamSessionService.end(robotUid, userId);
        return ApiResponse.success(null);
    }
}
