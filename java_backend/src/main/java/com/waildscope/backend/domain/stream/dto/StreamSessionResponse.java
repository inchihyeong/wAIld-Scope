package com.waildscope.backend.domain.stream.dto;

import java.time.LocalDateTime;

/**
 * 시청 세션 시작·갱신 응답. 정본은 docs/LIVEKIT_SYNC.md 4.2.
 *
 * @param room        LiveKit 룸 이름 = <b>{@code deviceId}</b> (예 {@code JIRI-CAM-01}).
 *                    2026-08-04 에 {@code robotUid} 에서 바뀌었다.
 *                    ★ 프론트는 <b>이 값을 그대로 써야 한다</b> — {@code robotUid} 로 룸 이름을
 *                    직접 조립하면 라파와 다른 방에 들어가고, 에러 없이 "영상이 안 나온다" 로만 보인다
 * @param canControl  조종 가능 여부(= LiveKit {@code canPublishData}).
 *                    <b>2026-08-04 부터 true 다</b> — 라파 워치독 확인(B-3)이 끝나 조종을 열었다.
 *                    프론트는 이 값으로 조작 UI 를 잠그고 "관전 모드"를 표시한다.
 *                    <b>지금은 시청자 전원이 true 다</b> — 조종권 락이 없어 동시 조작이 가능하다
 * @param viewerCount 지금 이 로봇을 보고 있는 사람 수(본인 포함)
 * @param expiresAt   토큰 만료(UTC). <b>영상이 이때 끊긴다는 뜻이 아니다</b> —
 *                    LiveKit 은 입장 시점에만 검증하므로 이미 붙은 연결은 유지된다.
 *                    재접속에 필요한 값이라 keepalive 로 갈아 끼운다
 */
public record StreamSessionResponse(
        String token,
        String wsUrl,
        String room,
        String identity,
        boolean canControl,
        int viewerCount,
        LocalDateTime expiresAt
) {}
