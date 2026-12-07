package com.waildscope.backend.domain.robot.dto;

/**
 * 로봇 등록 응답 (API_SPEC 4.3).
 *
 * <p><b>MQTT 접속 정보를 담지 않는다.</b> 서버가 자격증명을 발급하지 않고
 * 브로커에 계정을 수동 사전등록하기로 했다 (`TODO.md` A-13 결정 2 / B-5 종결).
 *
 * <p>등록이 만들어내는 건 두 가지뿐이다 — <b>{@code robotUid}</b>(= MQTT 토픽 이름이 정해진다)와
 * <b>팀 소유권</b>(= 누가 조종해도 되는지 판단할 근거가 생긴다).
 * 네트워크로는 아무 일도 일어나지 않는다. 로봇이 꺼져 있어도 등록은 된다.
 */
public record RobotCreatedResponse(
        Long id,
        String robotUid,
        String name,
        String deviceId
) {}
