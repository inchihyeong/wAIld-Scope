package com.waildscope.backend.domain.team.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * team_join_requests 테이블에 대응하는 POJO — 초대 코드로 들어온 가입 신청.
 * <p>
 * 신청자는 로그인 유저라 `user_id` FK 를 건다 (이메일 초대와 다른 점).
 * `pending_user_id` 는 generated column 이라 여기에 두지 않는다 (DB가 채운다).
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TeamJoinRequest {
    private Long id;
    private Long teamId;
    private Long userId;
    private JoinRequestStatus status;
    private LocalDateTime requestedAt;
    private LocalDateTime respondedAt;
    private Long respondedBy;
}
