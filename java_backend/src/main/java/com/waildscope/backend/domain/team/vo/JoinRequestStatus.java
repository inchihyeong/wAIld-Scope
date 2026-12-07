package com.waildscope.backend.domain.team.vo;

/**
 * 가입 신청 상태. 행은 지우지 않고 상태만 바꾼다(이력 보존).
 * <p>
 * PENDING 일 때만 `team_join_requests.pending_user_id` 가 채워져 중복 신청이 막힌다
 * (generated column — INSERT 에 직접 넣지 말 것). {@link InvitationStatus} 와 같은 규약이다.
 */
public enum JoinRequestStatus {
    PENDING,
    APPROVED,
    REJECTED,
    CANCELED
}
