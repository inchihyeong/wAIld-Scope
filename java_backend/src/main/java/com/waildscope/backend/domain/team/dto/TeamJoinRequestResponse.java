package com.waildscope.backend.domain.team.dto;

import java.time.LocalDateTime;

/** 팀 관리자가 보는 대기 중 가입 신청 1건. 승인/거절 판단에 쓰라고 신청자 정보를 함께 준다. */
public record TeamJoinRequestResponse(
        Long id,
        Long userId,
        String userName,
        String userEmail,
        LocalDateTime requestedAt
) {
}
