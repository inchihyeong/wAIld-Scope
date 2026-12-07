package com.waildscope.backend.domain.team.dto;

import java.time.LocalDateTime;

/**
 * 내가 보낸 가입 신청 (대기 중).
 * 승인되면 팀이 {@code GET /teams} 에 나타나고, 거절/취소되면 목록에서 사라진다 — PENDING 만 보여준다.
 */
public record MyJoinRequestResponse(
        Long id,
        Long teamId,
        String teamName,
        LocalDateTime requestedAt
) {
}
