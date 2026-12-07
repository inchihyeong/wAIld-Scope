package com.waildscope.backend.domain.control.mqtt;

import com.waildscope.backend.domain.control.dto.DriveCommand;
import com.waildscope.backend.global.config.AppProperties;
import com.waildscope.backend.global.livekit.LiveKitToken;
import org.eclipse.paho.client.mqttv3.IMqttMessageListener;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 실제 브로커에 붙어 <b>토픽과 페이로드가 계약대로 나가는지</b> 확인한다.
 * 이건 펌웨어팀과의 계약이라 단위 테스트로 대신할 수 없다 —
 * 라파가 구독할 문자열이 실제로 그 문자열인지는 바이트로 봐야 안다.
 *
 * <p>브로커가 없으면 조용히 건너뛴다. 브로커를 띄우려면:
 * <pre>cd C:\ssafy\workspace\mqtt && docker compose -f mqtt.yml up -d</pre>
 */
class RobotCommandPublisherIT {

    private static final String BROKER = "tcp://localhost:1883";
    private static final String ROBOT_UID = "robot-001";

    private MqttClient subscriber;
    private RobotCommandPublisher publisher;
    private final BlockingQueue<String> received = new LinkedBlockingQueue<>();

    @BeforeEach
    void setUp() throws Exception {
        assumeTrue(brokerIsUp(), "MQTT 브로커가 없어 건너뛴다 (mqtt/mqtt.yml 참고)");

        subscriber = new MqttClient(BROKER, "test-subscriber-" + System.nanoTime(), new MemoryPersistence());
        subscriber.connect(cleanSession());
        IMqttMessageListener collect = (topic, message) ->
                received.add(topic + " " + new String(message.getPayload()));
        subscriber.subscribe("robot/#", 1, collect);

        publisher = new RobotCommandPublisher(props(), new ObjectMapper());
        publisher.connect();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (publisher != null) {
            publisher.disconnect();
        }
        if (subscriber != null && subscriber.isConnected()) {
            subscriber.disconnect();
            subscriber.close();
        }
    }

    @Test
    @DisplayName("주행 명령이 robot/{uid}/cmd 로 steer·throttle 형태로 나간다")
    void publishesDriveCommand() throws Exception {
        publisher.publishDrive(ROBOT_UID, DriveCommand.of(-0.2, 0.5));

        assertThat(nextMessage())
                .isEqualTo("robot/robot-001/cmd {\"steer\":-0.2,\"throttle\":0.5}");
    }

    @Test
    @DisplayName("범위를 벗어난 값은 잘려서 나간다 — 서버를 통과한 값은 항상 -1~1 이다")
    void publishesClampedValues() throws Exception {
        publisher.publishDrive(ROBOT_UID, DriveCommand.of(9.9, -9.9));

        assertThat(nextMessage())
                .isEqualTo("robot/robot-001/cmd {\"steer\":1.0,\"throttle\":-1.0}");
    }

    @Test
    @DisplayName("E-stop 은 cmd 가 아니라 별도 토픽으로 나간다 (안전 규칙 3번)")
    void publishesEstopOnSeparateTopic() throws Exception {
        publisher.publishEstop(ROBOT_UID);

        assertThat(nextMessage())
                .isEqualTo("robot/robot-001/estop {\"estop\":true}");
    }

    @Test
    @DisplayName("로봇마다 토픽이 갈린다 — 고정 토픽이면 2대째부터 같이 움직인다")
    void topicIsPerRobot() throws Exception {
        publisher.publishDrive("robot-002", DriveCommand.NEUTRAL);

        assertThat(nextMessage()).startsWith("robot/robot-002/cmd ");
    }

    /**
     * ★ 라파가 이 페이로드만 보고 LiveKit 에 붙는다. 키 이름이 곧 계약이다.
     *
     * <p>단위 테스트로는 못 잡는 종류다 — 예전에 {@code isNeutral()} 헬퍼를 Jackson 이
     * getter 로 인식해 계약에 없는 키가 전선에 나간 적이 있다.
     */
    @Test
    @DisplayName("START 에 LiveKit 입장권이 실려 나간다")
    void startCarriesLiveKitToken() throws Exception {
        publisher.publishStreamStart(ROBOT_UID, new LiveKitToken(
                "eyJhbGciOi.jwt", "wss://p.livekit.cloud", ROBOT_UID, "robot-001-drive",
                LocalDateTime.parse("2026-08-03T07:00:00")));

        assertThat(nextMessage()).isEqualTo(
                "robot/robot-001/stream {\"action\":\"START\",\"token\":\"eyJhbGciOi.jwt\","
                        + "\"wsUrl\":\"wss://p.livekit.cloud\",\"room\":\"robot-001\"}");
    }

    /**
     * identity 는 JWT 의 {@code sub} 에 이미 있고 LiveKit SDK 가 거기서 읽어간다.
     * 페이로드에 또 실으면 같은 값이 두 군데가 되어 언젠가 어긋난다.
     */
    @Test
    @DisplayName("START 에 identity 를 싣지 않는다 — 토큰 안에 이미 있다")
    void startOmitsIdentity() throws Exception {
        publisher.publishStreamStart(ROBOT_UID, new LiveKitToken(
                "jwt", "wss://p.livekit.cloud", ROBOT_UID, "robot-001-drive",
                LocalDateTime.parse("2026-08-03T07:00:00")));

        assertThat(nextMessage()).doesNotContain("identity");
    }

    /**
     * STOP 에는 입장권이 필요 없다. null 필드가 나가면 라파가 빈 문자열을 파싱하려다 터진다.
     * {@code expiresAt} 도 안 나간다 — 라파가 쓰지 않고, 서버가 갱신을 밀어 주기 때문이다.
     */
    @Test
    @DisplayName("STOP 은 action 하나뿐이다 — 토큰 필드가 붙지 않는다")
    void stopHasNoTokenFields() throws Exception {
        publisher.publishStreamStop(ROBOT_UID);

        assertThat(nextMessage()).isEqualTo("robot/robot-001/stream {\"action\":\"STOP\"}");
    }

    private String nextMessage() throws InterruptedException {
        String message = received.poll(3, TimeUnit.SECONDS);
        assertThat(message).as("브로커에서 메시지를 받지 못했다").isNotNull();
        return message;
    }

    private static AppProperties props() {
        // iot-endpoint 를 비워 두면 로컬 mosquitto 모드다 (AWS 자격증명 없이 돈다)
        AppProperties.Mqtt mqtt = new AppProperties.Mqtt(BROKER, "", "", "", "robot", "", "ap-northeast-2");
        return new AppProperties(null, null, null, null, mqtt, null);
    }

    private static MqttConnectOptions cleanSession() {
        MqttConnectOptions options = new MqttConnectOptions();
        options.setCleanSession(true);
        options.setConnectionTimeout(2);
        return options;
    }

    private static boolean brokerIsUp() {
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress("localhost", 1883), 500);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
