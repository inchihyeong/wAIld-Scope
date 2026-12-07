package com.waildscope.backend.domain.team.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * team_invitations 테이블에 대응하는 POJO.
 * <p>
 * `pending_email` 은 generated column 이라 여기에 두지 않는다 (DB가 채운다).
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Invitation {
    private Long id;
    private Long teamId;
    private String email;
    private TeamRole role;
    private Long invitedBy;
    private InvitationStatus status;
    private String token;
    private LocalDateTime expiresAt;
    private LocalDateTime respondedAt;
    private LocalDateTime createdAt;
}
