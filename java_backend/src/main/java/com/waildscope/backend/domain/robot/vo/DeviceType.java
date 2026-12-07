package com.waildscope.backend.domain.robot.vo;

/**
 * 로봇에 달린 컴퓨팅 유닛. 정본은 docs/LIVEKIT_SYNC.md 2.2.
 *
 * <p>로봇 한 대에 둘이 달린다. <b>LiveKit 룸에서 서로 다른 참가자</b>라
 * identity 도 토큰도 API 키도 따로다 — 젯슨 키가 새도 라파는 안전해야 한다.
 */
public enum DeviceType {

    /** 라즈베리파이 5 — 주행 제어 + 주행 카메라. */
    PI("drive"),

    /** 젯슨 나노 — 카메라 + YOLO 동물 감지. AI 뷰는 2차. */
    JETSON("vision");

    private final String identitySuffix;

    DeviceType(String identitySuffix) {
        this.identitySuffix = identitySuffix;
    }

    /**
     * {@code JIRI-CAM-01-drive} 형태. <b>프론트가 이 값으로 트랙을 구분한다</b> —
     * 바꾸면 프론트·라파 양쪽이 같이 깨진다.
     *
     * <p>★ <b>2026-08-04 에 기준이 {@code robotUid} 에서 {@code deviceId} 로 바뀌었다</b>
     * (룸 이름과 같은 이유 — 장치는 자기 {@code deviceId} 만 안다). 룸과 identity 를
     * 서로 다른 값에서 만들면 <b>두 규칙이 따로 놀아 한쪽만 고칠 때 조용히 어긋난다.</b>
     */
    public String identityOf(String deviceId) {
        return deviceId + "-" + identitySuffix;
    }
}
