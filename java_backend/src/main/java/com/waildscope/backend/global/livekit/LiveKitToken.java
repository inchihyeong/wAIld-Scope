package com.waildscope.backend.global.livekit;

import java.time.LocalDateTime;

/**
 * 발급된 LiveKit 입장 토큰. 정본은 docs/LIVEKIT_SYNC.md 4장.
 *
 * @param wsUrl      접속 주소. 클라이언트가 하드코딩하지 않도록 서버가 같이 준다 —
 *                   프로젝트를 옮겨도 클라이언트 배포를 다시 하지 않는다
 * @param identity   이 토큰으로 입장할 참가자 이름. 프론트가 트랙 구분에 쓴다
 * @param expiresAt  UTC. 클라이언트가 <b>만료 전에</b> 갱신하라고 주는 값이다
 */
public record LiveKitToken(
        String token,
        String wsUrl,
        String room,
        String identity,
        LocalDateTime expiresAt
) {
}
