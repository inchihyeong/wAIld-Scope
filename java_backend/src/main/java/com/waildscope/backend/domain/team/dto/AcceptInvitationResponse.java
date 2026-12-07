package com.waildscope.backend.domain.team.dto;

import com.waildscope.backend.domain.team.vo.TeamRole;

/** 초대 수락 응답 (API_SPEC.md 2.3). 앱은 이 팀의 대시보드로 이동한다. */
public record AcceptInvitationResponse(
        Long teamId,
        String teamName,
        TeamRole role
) {
}
