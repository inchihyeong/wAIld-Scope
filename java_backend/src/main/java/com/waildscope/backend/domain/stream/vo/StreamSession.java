package com.waildscope.backend.domain.stream.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * stream_sessions 테이블에 대응하는 POJO. 정본은 docs/LIVEKIT_SYNC.md 3장.
 *
 * <p><b>{@code control_sessions} 와 다르다.</b> 조종은 로봇당 1명(배타적 락)이지만
 * 시청은 로봇당 N명이다. 이 테이블의 목적은 <b>"지금 몇 명이 보고 있나"</b> 하나뿐이다 —
 * 라파는 평소 LiveKit 에 붙어 있지 않고 볼 사람이 생겼을 때만 접속하므로
 * (배터리·발열·비용), 세는 근거가 없으면 START/STOP 을 판정할 수 없다.
 *
 * <p>★ <b>살아 있음의 기준은 {@code endedAt} 이 아니라 {@code lastKeepaliveAt} 이다.</b>
 * 브라우저를 강제 종료하면 DELETE 가 안 와서 행이 영영 "시청 중"으로 남고 라파가 계속 송출한다.
 * {@code control_sessions} 에서 이미 밟은 함정과 같다.
 *
 * <p>{@code activeUserId} 는 generated column 이라 <b>INSERT 에 넣지 않는다.</b>
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StreamSession {
    private Long id;
    private Long robotId;
    private Long userId;
    private LocalDateTime lastKeepaliveAt;
    private LocalDateTime startedAt;
    private LocalDateTime endedAt;
    private String endReason;
    private Long activeUserId;
}
