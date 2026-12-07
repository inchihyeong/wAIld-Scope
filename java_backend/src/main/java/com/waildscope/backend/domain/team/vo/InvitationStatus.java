package com.waildscope.backend.domain.team.vo;

/**
 * 초대 상태. 행은 지우지 않고 상태만 바꾼다(이력 보존).
 * <p>
 * PENDING 일 때만 `team_invitations.pending_email` 이 채워져 중복 초대가 막힌다
 * (generated column — INSERT 에 직접 넣지 말 것).
 */
public enum InvitationStatus {
    PENDING,
    ACCEPTED,
    DECLINED,
    EXPIRED,
    CANCELED
}
