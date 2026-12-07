package com.waildscope.backend.domain.control.dto;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 로봇에 실제로 발행되는 주행 명령. MQTT {@code robot/{robotUid}/cmd} 페이로드다.
 *
 * <pre>
 *   { "steer": -1.0 ~ 1.0, "throttle": -1.0 ~ 1.0 }
 *
 *   steer    -1 = 좌회전   |  +1 = 우회전
 *   throttle -1 = 후진     |  +1 = 전진
 *   둘 다 0  = 중립/정지
 * </pre>
 *
 * 앱→서버와 서버→MQTT 가 같은 이름·같은 범위라 <b>단위 변환이 없다.</b>
 * 변환 지점이 없으면 부호를 뒤집을 곳도 없다 — 조이스틱을 왼쪽으로 밀었는데
 * 로봇이 오른쪽으로 가는 사고는 대개 이 변환 한 줄에서 난다.
 * steer/throttle 을 좌·우 바퀴 PWM 으로 섞는 것은 라파가 한다.
 *
 * <p><b>안전 규칙 2번(clamping)이 사는 곳이다.</b> 서버가 1차, 라파가 2차로 막는다.
 * 서버 clamping 을 라파가 대신해 줄 거라 믿지 않는다.
 */
public record DriveCommand(double steer, double throttle) {

    /** 중립. 세션이 끊기거나 값이 이상할 때 보내는 기본값. */
    public static final DriveCommand NEUTRAL = new DriveCommand(0, 0);

    private static final double LIMIT = 1.0;
    /** 0.001 이면 어떤 모터도 구분 못 하는 해상도다. 페이로드를 10Hz 로 보내므로 짧을수록 좋다. */
    private static final int SCALE = 3;

    /**
     * 바깥에서 들어온 값을 안전한 범위로 깎아 만든다. <b>이 경로로만 만든다.</b>
     *
     * <ul>
     *   <li>{@code null} → 0. 필드가 빠진 건 "그대로 두라"가 아니라 "멈춰라"로 읽는다</li>
     *   <li>NaN·Infinity → 0. 그대로 흘리면 라파의 PWM 계산이 통째로 망가진다</li>
     *   <li>범위 밖 → -1.0 / 1.0 으로 절단</li>
     * </ul>
     */
    public static DriveCommand of(Double steer, Double throttle) {
        return new DriveCommand(sanitize(steer), sanitize(throttle));
    }

    private static double sanitize(Double raw) {
        if (raw == null || Double.isNaN(raw) || Double.isInfinite(raw)) {
            return 0;
        }
        double clamped = Math.max(-LIMIT, Math.min(LIMIT, raw));
        return BigDecimal.valueOf(clamped).setScale(SCALE, RoundingMode.HALF_UP).doubleValue();
    }

    // ⚠️ 이 record 는 그대로 MQTT 페이로드가 된다. 필드도 getter 도 함부로 늘리지 말 것 —
    //    Jackson 이 isXxx()/getXxx() 를 자동으로 직렬화해서 계약에 없는 키가 전선에 실린다.
    //    (실제로 isNeutral() 하나 때문에 {"steer":..,"throttle":..,"neutral":false} 가 나갔다)
}
