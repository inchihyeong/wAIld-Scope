package com.waildscope.backend.domain.robot.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * robots 테이블에 대응하는 POJO. MyBatis 가 기본 생성자로 만든 뒤 값을 채운다.
 *
 * <p><b>{@code id} 와 {@code robotUid} 를 헷갈리지 말 것.</b>
 * <ul>
 *   <li>{@code id} — 내부 PK. 외부에 노출하지 않고 FK 로만 쓴다</li>
 *   <li>{@code robotUid} — 외부 식별자(`robot-001`). <b>MQTT 토픽 이름이 되는 값</b>이라
 *       등록 후 절대 바꾸지 않는다. 바꾸면 로봇 펌웨어에 박힌 값과 어긋나 명령이 허공으로 간다</li>
 * </ul>
 *
 * <p>{@code controlKey} 는 1차 범위에서 쓰지 않는다(항상 null). 서버가 MQTT 자격증명을
 * 발급하지 않고 브로커에 계정을 수동 등록하기로 했다 — `TODO.md` A-13 결정 2.
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Robot {
    private Long id;
    private Long teamId;
    private String robotUid;
    /**
     * 엣지 장치 ID (예 {@code JIRI-CAM-01}). Core AI 가 감지를 보낼 때 쓰는 매핑 키다.
     * <b>{@code robotUid} 와 반대로 값을 정하는 쪽이 상류</b>라 서버가 만들지 않고 받아 적는다.
     * 비밀값이 아니다 — 페이로드·S3 객체 경로·로그에 그대로 드러난다.
     */
    private String deviceId;
    private String name;
    private Integer batteryLevel;
    private BigDecimal lastLat;
    private BigDecimal lastLng;
    private LocalDateTime lastSeenAt;
    private String streamUrl;
    private String controlKey;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime deletedAt;
}
