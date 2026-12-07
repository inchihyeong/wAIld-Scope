package com.waildscope.backend.domain.team.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** team_members 테이블에 대응하는 POJO. 유저↔팀 N:N 연결 + 팀 내 권한. */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TeamMember {
    private Long id;
    private Long teamId;
    private Long userId;
    private TeamRole role;
    private LocalDateTime joinedAt;
}
