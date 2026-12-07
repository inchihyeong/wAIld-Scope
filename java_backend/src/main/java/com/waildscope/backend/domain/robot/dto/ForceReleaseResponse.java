package com.waildscope.backend.domain.robot.dto;

/**
 * 조종 강제 회수 결과 (API_SPEC 7.4). 세션이 꼬였을 때의 비상구다.
 *
 * <p>해제할 세션이 없었으면 {@code releasedSessionId} 가 null 이고 그래도 200 이다(멱등).
 * 비상구는 "이미 풀려 있음"을 에러로 만들면 안 된다 — 급할 때 두 번 누르는 게 정상이다.
 */
public record ForceReleaseResponse(
        String robotUid,
        Long releasedSessionId,
        String releasedFrom
) {}
