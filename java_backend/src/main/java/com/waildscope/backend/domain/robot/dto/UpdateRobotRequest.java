package com.waildscope.backend.domain.robot.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 로봇 수정 (API_SPEC 4.4). 표시명과 엣지 장치 ID 를 바꿀 수 있다.
 *
 * <p>{@code robotUid} 는 바꿀 수 없다 — 로봇 펌웨어 설정파일에 박혀 있는 값이라
 * 서버에서만 바꾸면 구독 토픽이 어긋나 명령이 아무 데도 도착하지 않는다.
 *
 * @param deviceId 엣지 장치 ID. <b>등록 후에 채우는 경로가 여기다</b> —
 *                 로봇을 먼저 만들고 장치는 나중에 붙이는 순서가 정상이라
 *                 이걸 막으면 DB 를 손으로 고쳐야 한다.
 *                 <p>{@code null} 이면 <b>기존 값을 유지</b>한다. "안 보냄"과 "바꾸기"를
 *                 구분하지 않으면 이름만 바꾸려다 장치 연결이 끊긴다.
 *                 <p>★ <b>2026-08-04 부터 한 번만 정할 수 있다.</b> 비어 있던 값을 채우는 건
 *                 되지만 <b>이미 있는 값은 바꿀 수 없다</b>(400). {@code deviceId} 가
 *                 LiveKit 룸 이름이자 MQTT 토픽 키가 돼서, 바꾸면 로봇이 <b>옛 토픽을 구독한 채</b>
 *                 남아 START 도 estop 도 못 받고 시청자와 다른 룸에 들어간다 —
 *                 <b>에러가 하나도 안 나고 "안 된다" 로만 보인다.</b>
 *                 빈 문자열로 지우는 것도 같은 이유로 막혔다.
 *                 <p>장치를 진짜 교체했으면 로봇을 새로 등록한다. 감지 이력이 섞이지 않는다.
 */
public record UpdateRobotRequest(
        @NotBlank @Size(max = 100) String name,
        @Size(min = 1, max = 128) String deviceId
) {}
