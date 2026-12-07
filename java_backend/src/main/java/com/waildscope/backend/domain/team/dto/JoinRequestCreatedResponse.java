package com.waildscope.backend.domain.team.dto;

import com.waildscope.backend.domain.team.vo.JoinRequestStatus;

/** 가입 신청 생성 응답. 관리자의 승인을 기다리는 PENDING 상태로 시작한다. */
public record JoinRequestCreatedResponse(
        Long id,
        Long teamId,
        String teamName,
        JoinRequestStatus status
) {
}
