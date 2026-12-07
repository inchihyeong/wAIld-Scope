package com.waildscope.backend.domain.control.dto;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 안전 규칙 2번(clamping)의 서버측 1차 방어선을 검증한다.
 * 여기가 뚫리면 라파에 범위 밖 값이 그대로 나가고, 라파 2차 방어가 없으면 로봇이 튄다.
 */
class DriveCommandTest {

    @Nested
    @DisplayName("범위를 벗어난 값은 잘라낸다")
    class Clamping {

        @ParameterizedTest(name = "{0} → {1}")
        @CsvSource({
                "  1.5,  1.0",
                "  99.0, 1.0",
                " -1.5, -1.0",
                "-99.0, -1.0",
                "  1.0,  1.0",
                " -1.0, -1.0",
                "  0.5,  0.5",
        })
        void clampsToRange(double raw, double expected) {
            assertThat(DriveCommand.of(raw, raw).steer()).isEqualTo(expected);
            assertThat(DriveCommand.of(raw, raw).throttle()).isEqualTo(expected);
        }

        @Test
        @DisplayName("steer 와 throttle 은 따로 잘린다 — 한쪽이 범위 밖이라고 다른 쪽을 버리지 않는다")
        void clampsIndependently() {
            DriveCommand command = DriveCommand.of(5.0, 0.4);

            assertThat(command.steer()).isEqualTo(1.0);
            assertThat(command.throttle()).isEqualTo(0.4);
        }
    }

    @Nested
    @DisplayName("값을 신뢰할 수 없으면 중립(0)으로 떨어뜨린다")
    class FallsBackToNeutral {

        @Test
        @DisplayName("null 은 '그대로 두라'가 아니라 '멈춰라'다")
        void nullBecomesZero() {
            assertThat(DriveCommand.of(null, null)).isEqualTo(DriveCommand.NEUTRAL);
        }

        @Test
        @DisplayName("한쪽만 null 이어도 그쪽만 0 이 된다")
        void partialNull() {
            DriveCommand command = DriveCommand.of(null, 0.7);

            assertThat(command.steer()).isZero();
            assertThat(command.throttle()).isEqualTo(0.7);
        }

        @ParameterizedTest(name = "{0} → 0")
        @ValueSource(doubles = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
        @DisplayName("NaN·Infinity 를 흘리면 라파의 PWM 계산이 통째로 망가진다")
        void nonFiniteBecomesZero(double raw) {
            assertThat(DriveCommand.of(raw, raw)).isEqualTo(DriveCommand.NEUTRAL);
        }
    }

    @Nested
    @DisplayName("발행 페이로드를 짧게 유지한다")
    class Rounding {

        @Test
        @DisplayName("부동소수 오차가 그대로 나가지 않는다 — 10Hz 로 보내는 값이다")
        void roundsToThreeDecimals() {
            // 0.1 + 0.2 = 0.30000000000000004
            assertThat(DriveCommand.of(0.1 + 0.2, 0.0).steer()).isEqualTo(0.3);
        }

        @Test
        @DisplayName("0.001 미만은 버린다 — 어떤 모터도 구분하지 못하는 해상도다")
        void dropsSubMilliPrecision() {
            assertThat(DriveCommand.of(0.00049, 0.0).steer()).isZero();
        }
    }

    @Nested
    @DisplayName("MQTT 페이로드 형태")
    class Payload {

        @Test
        @DisplayName("키가 steer·throttle 두 개뿐이다 — 계약에 없는 필드가 섞이면 안 된다")
        void serializesExactlyTwoKeys() {
            String json = new tools.jackson.databind.ObjectMapper()
                    .writeValueAsString(DriveCommand.of(-0.2, 0.5));

            // getter 를 하나 늘리면 Jackson 이 조용히 키를 추가한다. 실제로 한 번 밟았다.
            assertThat(json).isEqualTo("{\"steer\":-0.2,\"throttle\":0.5}");
        }
    }
}
