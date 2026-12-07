package com.waildscope.backend.domain.team.vo;

/**
 * 팀 내 롤. 로봇 접근 판단은 이 값으로 한다 (users.role 은 전역 시스템 롤로 별개).
 * <p>
 * <b>OWNER 는 팀당 정확히 한 명이다.</b> DB 유니크 제약(uk_team_owner)으로도 막혀 있다.
 * 그래서 OWNER 는 소유권을 넘기기 전에는 팀을 나갈 수도, 제거될 수도 없다.
 * <p>
 * MANAGER 는 팀 운영(초대·팀 수정·MEMBER 제거)을 맡되 <b>권한 변경만은 못 한다</b> —
 * 그걸 허용하면 MANAGER 가 스스로 OWNER 가 될 수 있어 1인 소유 원칙이 무너진다.
 */
public enum TeamRole {
    OWNER,
    MANAGER,
    MEMBER;

    /** 팀 운영 권한 — 초대, 팀 정보 수정, MEMBER 제거. */
    public boolean canManage() {
        return this == OWNER || this == MANAGER;
    }
}
