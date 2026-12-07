package com.waildscope.backend.domain.robot.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 로봇 등록 요청 (API_SPEC 4.3).
 *
 * <p><b>{@code robotUid} 를 받지 않는다.</b> 서버가 자동 생성한다 —
 * 사람이 입력하면 중복·오타로 MQTT 토픽이 충돌한다.
 *
 * @param deviceId 엣지 장치 ID (예 {@code JIRI-CAM-01}). <b>이것만은 사람이 넣는다.</b>
 *                 {@code robotUid} 와 반대인 이유는 <b>값을 정하는 쪽이 우리가 아니기 때문</b>이다 —
 *                 Core AI 가 감지를 보낼 때 이 문자열로 오고, S3 객체 키에도
 *                 {@code observations/device_id=.../} 로 박혀 있다. 서버가 만들어내면 상류와 어긋난다.
 *                 <p><b>비밀값이 아니다.</b> 페이로드·객체 경로·로그에 그대로 드러나므로
 *                 인증에 쓰면 안 된다.
 *                 <p>★ <b>2026-08-04 부터 필수다.</b> 원래 선택값이었는데 LiveKit 룸 이름이
 *                 이 값으로 바뀌면서 <b>없으면 영상도 조종도 통째로 안 된다.</b>
 *                 비워 두면 그 로봇의 감지도 전부 거부되므로({@code DEVICE_NOT_REGISTERED})
 *                 어차피 쓸 수 없는 로봇이 만들어질 뿐이다 — 등록 시점에 끊는 게 낫다.
 */
public record CreateRobotRequest(
        @NotNull Long teamId,
        @NotBlank @Size(max = 100) String name,
        @NotBlank @Size(max = 128) String deviceId
) {}
