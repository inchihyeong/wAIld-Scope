package com.waildscope.backend.domain.team.dto;

/** 팀 초대 코드. 아직 발급하지 않았으면 {@code joinCode} 가 null 이다(코드 가입 비활성). */
public record JoinCodeResponse(
        Long teamId,
        String joinCode
) {
}
