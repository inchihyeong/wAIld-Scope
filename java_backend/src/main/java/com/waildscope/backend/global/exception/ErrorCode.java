package com.waildscope.backend.global.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * API 에러 코드. 정본은 docs/API_SPEC.md 0.2 표.
 * <p>
 * 클라이언트는 {@code code} 로 분기하고 {@code message} 를 그대로 노출한다.
 * 따라서 상수명(=code)을 바꾸면 프론트가 깨진다. 추가는 자유, 변경·삭제는 명세 합의 후.
 */
@Getter
@RequiredArgsConstructor
public enum ErrorCode {

    INVALID_INPUT(HttpStatus.BAD_REQUEST, "요청 값이 올바르지 않습니다."),

    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "인증이 필요합니다."),
    INVALID_ID_TOKEN(HttpStatus.UNAUTHORIZED, "유효하지 않은 구글 ID 토큰입니다."),

    FORBIDDEN_TEAM(HttpStatus.FORBIDDEN, "소속 팀이 아닙니다."),
    FORBIDDEN_ROBOT(HttpStatus.FORBIDDEN, "소속 팀의 로봇이 아닙니다."),
    REQUIRE_OWNER(HttpStatus.FORBIDDEN, "팀 OWNER 권한이 필요합니다."),
    REQUIRE_MANAGER(HttpStatus.FORBIDDEN, "팀 MANAGER 이상 권한이 필요합니다."),

    // 경로 자체가 없을 때. 리소스가 없는 것(TEAM_NOT_FOUND 등)과 구분해야
    // 프론트가 "오타" 와 "서버 장애" 를 가릴 수 있다.
    ENDPOINT_NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 경로를 찾을 수 없습니다."),
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "지원하지 않는 요청 방식입니다."),

    TEAM_NOT_FOUND(HttpStatus.NOT_FOUND, "팀을 찾을 수 없습니다."),
    ROBOT_NOT_FOUND(HttpStatus.NOT_FOUND, "로봇을 찾을 수 없습니다."),
    DEVICE_NOT_FOUND(HttpStatus.NOT_FOUND, "등록되지 않은 장치입니다."),
    DETECTION_NOT_FOUND(HttpStatus.NOT_FOUND, "감지 기록을 찾을 수 없습니다."),
    // 그날 리포트가 없다. 빈 응답 대신 404 인 이유: 프론트가 빈 마크다운을 렌더링하면
    // "리포트가 없는 날"(정상)과 "본문이 비어 온 날"(장애)이 화면에서 구분되지 않는다.
    REPORT_NOT_FOUND(HttpStatus.NOT_FOUND, "해당 날짜의 리포트가 없습니다."),
    INDIVIDUAL_NOT_FOUND(HttpStatus.NOT_FOUND, "개체를 찾을 수 없습니다."),
    SPECIES_NOT_FOUND(HttpStatus.NOT_FOUND, "종을 찾을 수 없습니다."),
    INVITATION_NOT_FOUND(HttpStatus.NOT_FOUND, "초대를 찾을 수 없습니다."),
    JOIN_REQUEST_NOT_FOUND(HttpStatus.NOT_FOUND, "가입 신청을 찾을 수 없습니다."),
    INVALID_JOIN_CODE(HttpStatus.NOT_FOUND, "유효하지 않은 초대 코드입니다."),

    // 엣지 장치 ID 는 감지 수신의 매핑 키다. 둘이 같으면 어느 로봇의 관측인지 정할 수 없다.
    DUPLICATE_DEVICE_ID(HttpStatus.CONFLICT, "이미 다른 로봇에 등록된 장치 ID 입니다."),
    // 종 코드는 마스터의 PK 이자 차트 색 인덱스의 기준이다. 등록은 "새로 만들겠다" 는
    // 명시적 요청이라, 이미 있으면 조용히 삼키지 않고 알려 준다 (자동 등록은 INSERT IGNORE 로 삼킨다).
    DUPLICATE_SPECIES_CODE(HttpStatus.CONFLICT, "이미 등록된 종 코드입니다."),
    // 같은 gold_run_id 로 내용이 다른 스냅샷이 왔다. 계약 4장이 자동 덮어쓰기를 금지한다 —
    // Airflow 는 실패로 보고 사람이 확인해야 한다.
    GOLD_RUN_CONFLICT(HttpStatus.CONFLICT, "같은 gold_run_id 로 다른 내용이 이미 저장돼 있습니다."),
    DUPLICATE_INVITATION(HttpStatus.CONFLICT, "이미 초대된 이메일입니다."),
    DUPLICATE_JOIN_REQUEST(HttpStatus.CONFLICT, "이미 가입 신청 중입니다."),
    ALREADY_MEMBER(HttpStatus.CONFLICT, "이미 팀원입니다."),
    // OWNER 는 팀당 1명이라, 소유권을 넘기기 전에는 팀을 벗어날 수 없다
    LAST_OWNER(HttpStatus.CONFLICT, "OWNER 는 다른 팀원에게 소유권을 넘긴 뒤에만 나갈 수 있습니다."),
    // 팀을 지우면 그 로봇에 접근할 경로가 없어진다 — 로봇 권한이 팀 소속으로만 판정되기 때문이다.
    // 로봇도 그 감지 이력도 아무도 못 보는 채로 남으므로, 로봇을 먼저 정리하게 한다.
    TEAM_HAS_ROBOTS(HttpStatus.CONFLICT, "로봇이 남아 있어 팀을 삭제할 수 없습니다. 로봇을 먼저 삭제하세요."),
    ROBOT_OFFLINE(HttpStatus.CONFLICT, "로봇이 오프라인입니다."),
    CONTROL_OCCUPIED(HttpStatus.CONFLICT, "다른 사용자가 조종 중입니다."),

    INVITATION_EXPIRED(HttpStatus.GONE, "만료된 초대입니다."),
    SESSION_TIMEOUT(HttpStatus.GONE, "조종 세션이 만료되었습니다."),

    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 오류가 발생했습니다.");

    private final HttpStatus status;
    private final String message;
}
