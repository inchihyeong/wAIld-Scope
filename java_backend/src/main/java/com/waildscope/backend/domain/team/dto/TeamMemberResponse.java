package com.waildscope.backend.domain.team.dto;

import com.waildscope.backend.domain.team.vo.TeamRole;

import java.time.LocalDateTime;

/** 팀원 목록 (API_SPEC.md 3.4). `isMe` 는 매퍼가 현재 userId 와 비교해 채운다. */
public record TeamMemberResponse(
        Long userId,
        String name,
        String email,
        String profileImage,
        TeamRole role,
        LocalDateTime joinedAt,
        boolean isMe
) {
}
