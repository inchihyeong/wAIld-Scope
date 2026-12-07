package com.waildscope.backend.domain.control.mqtt;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.waildscope.backend.domain.control.dto.DriveCommand;
import com.waildscope.backend.global.config.AppProperties;
import com.waildscope.backend.global.exception.BusinessException;
import com.waildscope.backend.global.exception.ErrorCode;
import com.waildscope.backend.global.livekit.LiveKitToken;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.paho.client.mqttv3.IMqttToken;
import org.eclipse.paho.client.mqttv3.MqttAsyncClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 로봇 제어 명령을 MQTT 로 발행한다. <b>Spring 이 발행자, 라파가 구독자다.</b>
 * LTE/CGNAT 환경이라 양쪽 모두 브로커로 바깥 연결을 유지해 NAT 를 우회한다.
 *
 * <p>토픽은 로봇별로 나눈다 — 고정 토픽(`robot/cmd`)을 쓰면 로봇이 2대가 되는 순간
 * 모든 로봇이 같은 명령에 반응한다.
 * <pre>
 *   robot/{deviceId}/stream  QoS 1   영상 송출 START/STOP (입장권 포함)
 *   robot/{deviceId}/estop   QoS 1   비상정지 (반드시 도착해야 함)
 *   robot/{deviceId}/cmd     QoS 0   주행 — ★ 폐기됨 (LiveKit DataChannel 로 대체)
 * </pre>
 *
 * <h2>★ 토픽 키가 {@code deviceId} 다 (2026-08-04, {@code robotUid} 에서 변경)</h2>
 * <b>라파는 자기 {@code deviceId} 만 알고 있고 AWS IoT 인증도 그 값으로 한다.</b>
 * {@code robotUid} 는 서버가 채번한 값이라 장치가 모른다 — 그 이름으로 쏘면
 * <b>아무도 구독하지 않는 토픽에 발행되고, 로그에는 성공이 찍히며, 로봇은 반응하지 않는다.</b>
 * 폐기된 {@code cmd} 토픽으로 정지를 쏘던 것과 같은 종류의 사고다 (TODO.md A-20).
 *
 * <p>이제 LiveKit 룸·identity·MQTT 토픽이 전부 {@code deviceId} 하나로 통일됐다.
 * ⚠️ 그래서 <b>{@code deviceId} 는 등록 후 바꿀 수 없다</b> — 바뀌면 로봇이 옛 토픽을
 * 구독한 채 남아 START 도 estop 도 못 받는다 ({@code UpdateRobotRequest} 참고).
 */
@Slf4j
@Component
public class RobotCommandPublisher {

    private static final int QOS_DRIVE = 0;
    private static final int QOS_ESTOP = 1;
    /** E-stop 전달 확인을 기다리는 한계. 넘으면 실패로 본다. */
    private static final long ESTOP_TIMEOUT_MS = 2_000;
    /** 주행 발행 실패 로그 간격. 10Hz 라 매번 찍으면 로그가 초당 10줄씩 쌓인다. */
    private static final long DRIVE_LOG_INTERVAL_MS = 5_000;

    /** Paho 에게 주는 연결 제한. {@link #CONNECT_WAIT_MS} 와 짝이다 — 아래 주석. */
    private static final int CONNECT_TIMEOUT_SECONDS = 5;

    /**
     * ★ <b>{@link #CONNECT_TIMEOUT_SECONDS} 보다 반드시 길어야 한다.</b>
     *
     * <p>예전엔 이 값이 2초로 connectionTimeout(5초)보다 <b>짧았다.</b> 그러면
     * {@code waitForCompletion} 이 먼저 손을 떼는데 <b>밑에서 연결은 아직 진행 중</b>이다.
     * 그 상태로 락을 놓으면 다음 스레드가 {@code isConnected()==false} 를 보고 또
     * {@code connect()} 를 불러 <b>32110(CONNECT_IN_PROGRESS)</b> 이 난다 —
     * 락을 건 목적이 바로 그걸 막는 것이었는데 타임아웃이 어긋나서 무력화돼 있었다.
     */
    private static final long CONNECT_WAIT_MS = 6_000;

    /**
     * 연결 실패 후 다시 시도하기까지 쉬는 시간.
     *
     * <p><b>이게 없으면 인증이 깨져 있을 때 모든 요청이 재연결 비용을 문다.</b>
     * IoT 자격증명이 틀리면 몇 번을 시도해도 403 이라, 발행할 때마다 붙어 보는 건
     * 순수한 낭비이고 요청 스레드만 잡아먹는다. 그동안은 시도조차 하지 않고 즉시 실패시킨다.
     */
    private static final long CONNECT_BACKOFF_MS = 10_000;

    private final AppProperties.Mqtt props;
    private final ObjectMapper objectMapper;
    private final MqttAsyncClient client;
    /** AWS IoT 모드에서만 채워진다. 로컬 mosquitto 면 null 이다. */
    private final AwsIotPresigner presigner;
    private final AwsCredentialsProvider credentialsProvider;

    private volatile long lastDriveFailureLoggedAt = 0;

    /**
     * 연결 시도 중복 방지. <b>{@code synchronized} 가 아니라 {@code tryLock} 인 게 핵심이다.</b>
     *
     * <p>{@code synchronized} 로 두면 연결이 안 되는 동안 발행하려는 스레드가 전부 모니터
     * 앞에 <b>줄을 선다.</b> 요청 10개면 마지막은 앞의 9개가 각각 타임아웃을 다 쓴 뒤에야
     * 차례가 온다 — 밖에서 보면 서버가 멈춘 것과 구분되지 않는다.
     *
     * <p>{@code tryLock} 이면 <b>먼저 들어온 하나만 연결을 시도하고 나머지는 즉시 실패</b>한다.
     * 실패의 결과가 안전한 쪽이라 이게 맞다 — START 는 갱신 스케줄러가 10분마다 다시 밀고,
     * 주행은 워치독이 세우며, E-stop 만 호출자에게 예외로 알린다.
     */
    private final ReentrantLock connectLock = new ReentrantLock();

    /** 이 시각 전에는 재연결을 시도하지 않는다. 0 이면 제한 없음. */
    private volatile long nextConnectAttemptAt = 0;

    /**
     * 마지막 연결 실패 원인 요약.
     *
     * <p>백오프 중에 실패한 발행은 <b>결과일 뿐 원인이 아니다.</b> 그때 "연결 안 됨" 만 찍으면
     * 로그를 아무리 뒤져도 진짜 이유(403·DNS·서명)를 못 찾는다. 여기 담아 두고 같이 남긴다.
     */
    private volatile String lastConnectFailure = null;

    public RobotCommandPublisher(AppProperties appProperties, ObjectMapper objectMapper) throws MqttException {
        this.props = appProperties.mqtt();
        this.objectMapper = objectMapper;
        if (props.awsIot()) {
            this.credentialsProvider = DefaultCredentialsProvider.create();
            this.presigner = new AwsIotPresigner(
                    props.iotEndpoint(), props.region(), credentialsProvider, Clock.systemUTC());
        } else {
            this.credentialsProvider = null;
            this.presigner = null;
        }
        this.client = new MqttAsyncClient(serverUri(props), resolveClientId(props), new MemoryPersistence());
    }

    /**
     * Paho 는 생성 시점에 주소를 요구하는데 IoT 모드의 진짜 주소(서명 URL)는 연결할 때
     * 만들어진다. 그래서 서명 없는 뼈대만 넣어 두고 {@code setServerURIs} 로 덮어쓴다.
     */
    private static String serverUri(AppProperties.Mqtt props) {
        return props.awsIot()
                ? "wss://" + props.iotEndpoint() + AwsIotPresigner.PATH
                : props.brokerUrl();
    }

    /**
     * clientId 가 겹치면 브로커가 앞선 연결을 끊는다. 서버를 2개 띄우거나 재배포 직후
     * 옛 연결이 남아 있으면 서로 밀어내는 무한 재연결이 되므로 임의 접미사를 붙인다.
     *
     * <p>★ <b>AWS IoT 정책은 이 이름을 리소스로 검사한다</b>({@code client/...}).
     * 접미사가 매번 바뀌므로 정책도 {@code client/waildscope-server-*} 처럼 와일드카드여야 한다.
     * 고정 이름으로 써 두면 기동할 때마다 다른 이름으로 붙어 <b>전부 거부된다.</b>
     */
    private static String resolveClientId(AppProperties.Mqtt props) {
        String configured = props.clientId();
        if (configured != null && !configured.isBlank()) {
            return configured;
        }
        return "waildscope-server-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * 브로커가 죽어 있어도 애플리케이션은 뜬다. 제어를 안 쓰는 API(인증·팀)까지
     * 같이 못 쓰게 만들 이유가 없다. 연결은 발행 시점에 다시 시도한다.
     */
    @PostConstruct
    void connect() {
        // 기동 경로도 발행 경로와 같은 함수를 쓴다. 따로 두면 실패 처리·로그가 두 벌이 되고,
        // 여기서 실패했을 때 백오프가 안 걸려 첫 요청들이 다시 같은 비용을 문다.
        connectLock.lock();
        try {
            connectOnce();
        } catch (MqttException e) {
            // 원인은 connectOnce 가 이미 남겼다. 여기선 "그래도 기동한다" 만 알린다 —
            // 제어를 안 쓰는 API(인증·팀·감지)까지 못 쓰게 만들 이유가 없다.
            log.warn("MQTT 초기 연결 실패 — 애플리케이션은 기동하고 발행 시 재시도한다.");
        } finally {
            connectLock.unlock();
        }
    }

    private MqttConnectOptions connectOptions() {
        MqttConnectOptions options = new MqttConnectOptions();
        // 서버는 구독을 하지 않으므로 세션을 남길 이유가 없다
        options.setCleanSession(true);
        // ★ CONNECT_WAIT_MS 와 짝이다. 이 값을 올리면 그쪽도 같이 올려야 한다 —
        //   waitForCompletion 이 더 짧으면 연결이 진행 중인 채로 락이 풀려 32110 이 난다.
        options.setConnectionTimeout(CONNECT_TIMEOUT_SECONDS);
        options.setKeepAliveInterval(30);

        if (props.awsIot()) {
            // ★ 서명 URL 은 만료되고, Paho 의 automaticReconnect 는 "처음 받은 주소"를 그대로
            //   재사용한다. 켜 두면 만료된 URL 로 영원히 재시도하며 로그에는 재연결 시도만 찍힌다.
            //   대신 ensureConnected() 가 발행 시점에 새로 서명해서 붙는다.
            options.setAutomaticReconnect(false);
            options.setServerURIs(new String[]{presigner.presign()});
            // 아이디/비밀번호는 IoT Core 가 보지 않는다. 인증은 URL 의 서명으로 끝난다.
            return options;
        }

        options.setAutomaticReconnect(true);
        if (props.username() != null && !props.username().isBlank()) {
            options.setUserName(props.username());
            options.setPassword(props.password().toCharArray());
        }
        return options;
    }

    /** 로그에 서명 URL 을 그대로 찍지 않는다 — 쿼리스트링이 곧 접속 자격증명이다. */
    private String brokerLabel() {
        return props.awsIot() ? "AWS IoT " + props.iotEndpoint() : props.brokerUrl();
    }

    @PreDestroy
    void disconnect() {
        try {
            if (client.isConnected()) {
                client.disconnect().waitForCompletion(1_000);
            }
            client.close();
        } catch (MqttException e) {
            log.warn("MQTT 종료 중 오류: {}", e.getMessage());
        }
        if (credentialsProvider instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                log.warn("자격증명 provider 종료 중 오류: {}", e.getMessage());
            }
        }
    }

    /**
     * 주행 명령 발행. QoS 0, 전달 확인을 기다리지 않는다.
     *
     * <p>★ <b>이 경로는 LiveKit 전환으로 폐기됐다. 지금 라파는 {@code cmd} 를 구독하지 않는다.</b>
     * 조종 명령은 프론트 → LiveKit DataChannel → 라파로 직행하고 서버는 명령 경로에 없다
     * (LIVEKIT_SYNC.md 5장). 호출부는 없고 통합 테스트만 남아 있다 —
     * 나중에 서버가 명령을 실어야 할 일이 생기면 그때 토픽부터 다시 합의할 것.
     *
     * <p><b>실패해도 예외를 던지지 않는다.</b> 10Hz 로 최신값을 계속 덮어쓰는 흐름이라
     * 한 건이 유실돼도 다음 명령이 100ms 뒤에 온다. 그리고 명령이 아예 끊기면
     * 라파 워치독이 500ms 뒤 로봇을 세운다 — <b>실패의 기본 결과가 "정지"라 안전하다.</b>
     */
    public void publishDrive(String deviceId, DriveCommand command) {
        try {
            publish(topic(deviceId, "cmd"), command, QOS_DRIVE);
        } catch (MqttException e) {
            logDriveFailure(deviceId, e);
        }
    }

    /**
     * 비상정지 발행. QoS 1 로 보내고 전달을 확인한다.
     *
     * <p><b>실패하면 예외를 던진다.</b> 주행과 반대인 이유는 실패의 결과가 다르기 때문이다 —
     * 주행은 안 가면 로봇이 서지만, E-stop 은 안 가면 로봇이 <b>계속 움직인다.</b>
     * 워치독이 커버해 주지 않는 유일한 경로라 호출자가 반드시 알아야 한다.
     *
     * <p>일반 명령과 토픽을 나눈 이유도 같다. 같은 큐에 STOP 을 태우면 앞서 밀어 넣은
     * MOVE 뒤에 줄을 서게 되어 "우선"이 아니다 (안전 규칙 3번).
     *
     * <p>★ <b>LiveKit 전환 이후 서버가 로봇을 세울 수 있는 유일한 경로다.</b>
     * 조종 명령이 DataChannel 로 옮겨가면서 {@code cmd} 토픽이 폐기됐고,
     * 서버는 더 이상 중립 주행값을 실어 보낼 수 없다.
     *
     * <p>⚠️ <b>수신 후 동작이 아직 미결이다</b> — 단순 정지인지 잠금인지, 잠금이면 해제 방법이
     * 무엇인지 라파팀 답이 필요하다 (EMBEDDED_SYNC.md S-2 · LIVEKIT_SYNC.md 10장 5번).
     * 잠금이라면 강제 회수 뒤 다음 사람이 바로 몰지 못한다.
     */
    public void publishEstop(String deviceId) {
        try {
            IMqttToken token = publish(topic(deviceId, "estop"), new EstopPayload(true), QOS_ESTOP);
            token.waitForCompletion(ESTOP_TIMEOUT_MS);
            log.info("E-stop 발행 완료: {}", deviceId);
        } catch (MqttException e) {
            log.error("E-stop 발행 실패 — 로봇이 계속 움직일 수 있다: deviceId={} broker={} {}",
                    deviceId, brokerLabel(), describe(e), e);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "비상정지 전송에 실패했습니다.");
        }
    }

    /**
     * 영상 송출 시작/중지 지시 (LIVEKIT_SYNC.md 5장). 토픽 {@code robot/{uid}/stream}, QoS 1.
     *
     * <p><b>라파는 평소 LiveKit 에 붙어 있지 않다.</b> 24시간 인코딩·업링크를 돌리면
     * 배터리가 깎이고 Pi 가 스로틀링에 걸리며 800kbps × 24h = 8.6GB/일이 나간다.
     * 그래서 볼 사람이 생겼을 때만 이 신호로 깨운다.
     *
     * <p><b>실패해도 예외를 던지지 않는다.</b> 던지면 트랜잭션이 말려 <b>정상적으로 만들어진
     * 시청 세션까지 사라진다</b> — 라파가 이미 붙어 있는 경우엔 영상이 잘 나오는데도 실패가 된다.
     * 대신 두 방향 모두 안전한 쪽으로 기운다: START 가 안 가면 프론트가 "연결 중"에서 멈추고,
     * STOP 이 안 가면 라파 자체 타임아웃("N분간 START 갱신 없으면 스스로 퇴장")이 받아 준다.
     *
     * <p>같은 action 이 여러 번 가도 된다 — 동시에 두 명이 들어오면 START 가 두 번 나갈 수 있고,
     * <b>라파 쪽에서 멱등하게 처리한다.</b> 덜 보내는 것보다 더 보내는 편이 안전하다.
     *
     * <h2>★ START 에 LiveKit 입장권을 실어 보낸다 (2026-08-03 변경)</h2>
     * 예전엔 라파가 {@code POST /internal/v1/devices/{deviceId}/{type}/token} 을 직접 불러
     * 토큰을 받아 갔는데, <b>계약서에 우리 서버 주소가 없어서 라파가 부를 대상이 없었다.</b>
     * 라파는 MQTT 만 알면 되도록 바꿨다.
     *
     * <p><b>보안이 나빠지지 않는다.</b> 그 HTTP 경로는 애초에 인증이 없었다 —
     * {@code deviceId} 는 감지 페이로드·S3 키·로그에 드러나는 공개값이라 아는 사람은 누구나
     * 발행 토큰을 받을 수 있었다. 반면 이 토픽은 <b>IoT 정책이 그 로봇만 구독</b>하게 막는다.
     *
     * <p>{@code retained=false} 라 브로커에 토큰이 남지 않는다.
     */
    public void publishStreamStart(String deviceId, LiveKitToken token) {
        publishStream(deviceId, StreamAction.START, new StreamPayload(
                StreamAction.START.name(), token.token(), token.wsUrl(), token.room()));
    }

    /** 송출 중지. 입장권이 필요 없으므로 {@code {"action":"STOP"}} 만 나간다. */
    public void publishStreamStop(String deviceId) {
        publishStream(deviceId, StreamAction.STOP, StreamPayload.stop());
    }

    private void publishStream(String deviceId, StreamAction action, StreamPayload payload) {
        try {
            publish(topic(deviceId, "stream"), payload, QOS_ESTOP)
                    .waitForCompletion(ESTOP_TIMEOUT_MS);
            // ★ 토큰을 로그에 찍지 않는다 — 쿼리스트링이 곧 자격증명인 서명 URL 과 같은 이유다.
            log.info("영상 송출 지시: deviceId={}, action={}", deviceId, action);
        } catch (MqttException e) {
            // ★ START 가 안 나가면 프론트는 "연결 중" 에서 멈추고 에러가 아무 데도 안 뜬다.
            //   여기 로그가 그 증상의 유일한 단서라 원인까지 남긴다.
            log.error("영상 송출 지시 실패: deviceId={} action={} broker={} {}"
                            + " (START 면 영상이 안 붙고, STOP 이면 라파가 계속 송출한다)",
                    deviceId, action, brokerLabel(), describe(e), e);
        }
    }

    private IMqttToken publish(String topic, Object payload, int qos) throws MqttException {
        requireRoutableTopic(topic);
        ensureConnected();
        MqttMessage message = new MqttMessage(objectMapper.writeValueAsString(payload)
                .getBytes(StandardCharsets.UTF_8));
        message.setQos(qos);
        // retained 를 쓰지 않는다 — 브로커가 마지막 명령을 붙들고 있다가
        // 나중에 접속한 로봇에게 흘리면 아무도 조종하지 않는데 로봇이 움직인다.
        message.setRetained(false);
        return client.publish(topic, message);
    }

    /**
     * automaticReconnect 는 "한 번 붙은 뒤 끊긴 경우"에만 동작한다. 최초 연결이 실패한 상태면
     * 스스로 복구하지 않으므로 여기서 직접 시도한다.
     *
     * <p>AWS IoT 모드에서는 automaticReconnect 를 아예 끄고 이 경로만 쓴다 —
     * {@code connectOptions()} 가 매번 <b>새로 서명한 URL</b> 을 만들기 때문이다.
     * IoT 는 임시 자격증명이 만료되면 연결을 끊는데(EC2 역할이면 몇 시간마다),
     * 그때도 다음 발행이 여기로 들어와 다시 붙는다.
     *
     * <h2>★ 기다리지 않는다</h2>
     * 연결이 안 되는 상황에서 <b>기다리는 쪽이 훨씬 위험하다.</b> 예전엔
     * {@code synchronized} 라 발행하려는 스레드가 전부 줄을 섰고, 그 스레드들이
     * <b>DB 트랜잭션을 쥔 채</b> 대기해서 커넥션 풀이 마르면 MQTT 와 무관한 API 까지
     * 통째로 멈췄다. 지금은 셋 다 즉시 실패한다:
     *
     * <ul>
     *   <li>백오프 중이면 → 시도 안 함</li>
     *   <li>다른 스레드가 연결 중이면 → 기다리지 않음</li>
     *   <li>연결 자체가 실패하면 → 백오프를 걸어 다음 요청들을 보호</li>
     * </ul>
     *
     * <p>실패해도 안전한 쪽으로 기운다. START 는 {@code StreamTokenRefresher} 가 10분마다
     * 다시 밀어 스스로 복구되고, 주행은 워치독이 로봇을 세우며, E-stop 만 예외로 알린다.
     */
    private void ensureConnected() throws MqttException {
        if (client.isConnected()) {
            return;
        }

        long remainingBackoff = nextConnectAttemptAt - System.currentTimeMillis();
        if (remainingBackoff > 0) {
            // 진짜 원인은 백오프를 걸 때 WARN 으로 이미 한 번 찍혔다. 여기서 매 발행마다
            // 같은 내용을 반복하면 로그가 원인을 덮어버리므로, 그때 남긴 요약만 달아 준다.
            log.debug("MQTT 연결 재시도 대기 중 ({}ms 남음). 마지막 실패: {}",
                    remainingBackoff, lastConnectFailure);
            throw notConnected();
        }

        // 이미 누가 붙고 있으면 그 결과를 기다리지 않는다. 기다리면 그게 곧 줄서기다.
        if (!connectLock.tryLock()) {
            log.debug("다른 스레드가 MQTT 연결 중이라 이번 발행은 건너뛴다.");
            throw notConnected();
        }
        try {
            // 락을 잡는 사이에 다른 스레드가 붙였을 수 있다.
            if (client.isConnected()) {
                return;
            }
            connectOnce();
        } finally {
            connectLock.unlock();
        }
    }

    private static MqttException notConnected() {
        return new MqttException(MqttException.REASON_CODE_CLIENT_NOT_CONNECTED);
    }

    /**
     * 실제 연결 1회. 성공하면 백오프를 풀고, 실패하면 건다.
     *
     * <p>★ <b>{@code RuntimeException} 을 따로 잡는다.</b> IoT 모드에서 {@code connectOptions()} 는
     * 자격증명을 해석하고 URL 을 서명하는데, 그게 실패하면 {@code SdkClientException} 처럼
     * <b>{@code MqttException} 이 아닌</b> 예외가 나온다. 그대로 두면 호출부의
     * {@code catch (MqttException)} 을 전부 통과해 <b>요청이 그냥 터지고, 백오프도 안 걸려
     * 다음 요청이 같은 비용을 다시 문다.</b> 지금처럼 IoT 자격증명이 문제일 때 정확히 밟는 자리다.
     */
    private void connectOnce() throws MqttException {
        try {
            client.connect(connectOptions()).waitForCompletion(CONNECT_WAIT_MS);
            nextConnectAttemptAt = 0;
            lastConnectFailure = null;
            log.info("MQTT 연결됨: {} (clientId={})", brokerLabel(), client.getClientId());
        } catch (MqttException e) {
            backOff(describe(e));
            log.warn("MQTT 연결 실패: broker={} {} — {}초간 재시도하지 않는다",
                    brokerLabel(), lastConnectFailure, CONNECT_BACKOFF_MS / 1000, e);
            throw e;
        } catch (RuntimeException e) {
            backOff(rootMessage(e));
            log.error("MQTT 접속 준비 실패 (자격증명·서명): broker={} cause={} — {}초간 재시도하지 않는다."
                            + " IoT 모드는 EC2 역할에 iot:Connect·iot:Publish 가 있어야 한다.",
                    brokerLabel(), lastConnectFailure, CONNECT_BACKOFF_MS / 1000, e);
            // MqttException 으로 감싸 호출부의 기존 catch 가 잡게 한다.
            throw new MqttException(MqttException.REASON_CODE_CLIENT_EXCEPTION, e);
        }
    }

    private void backOff(String reason) {
        nextConnectAttemptAt = System.currentTimeMillis() + CONNECT_BACKOFF_MS;
        lastConnectFailure = reason;
    }

    /**
     * 실패 원인을 한 줄로. <b>{@code getMessage()} 만으로는 부족하다</b> —
     * Paho 는 "서버에 연결할 수 없음" 같은 뭉뚱그린 문구를 주고, 진짜 단서(403, 인증서,
     * DNS)는 원인 예외에 들어 있다.
     */
    private static String describe(MqttException e) {
        return "code=" + e.getReasonCode() + "(" + reasonName(e.getReasonCode()) + ")"
                + " cause=" + rootMessage(e);
    }

    /** 자주 보는 코드만 이름을 붙인다. 숫자만 남기면 매번 찾아봐야 한다. */
    private static String reasonName(int reasonCode) {
        return switch (reasonCode) {
            case MqttException.REASON_CODE_CLIENT_EXCEPTION -> "CLIENT_EXCEPTION";
            case MqttException.REASON_CODE_BROKER_UNAVAILABLE -> "BROKER_UNAVAILABLE";
            case MqttException.REASON_CODE_FAILED_AUTHENTICATION -> "FAILED_AUTHENTICATION";
            case MqttException.REASON_CODE_NOT_AUTHORIZED -> "NOT_AUTHORIZED";
            case MqttException.REASON_CODE_CLIENT_TIMEOUT -> "CLIENT_TIMEOUT";
            case MqttException.REASON_CODE_CLIENT_NOT_CONNECTED -> "CLIENT_NOT_CONNECTED";
            case MqttException.REASON_CODE_SERVER_CONNECT_ERROR -> "SERVER_CONNECT_ERROR";
            case MqttException.REASON_CODE_CLIENT_CONNECTED -> "CLIENT_CONNECTED";
            case MqttException.REASON_CODE_CONNECT_IN_PROGRESS -> "CONNECT_IN_PROGRESS";
            default -> "UNKNOWN";
        };
    }

    /** 원인 사슬의 끝. 거기에 HTTP 403·SSL·DNS 같은 실제 단서가 들어 있다. */
    private static String rootMessage(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName() + ": " + root.getMessage();
    }

    private String topic(String deviceId, String suffix) {
        return props.topicPrefix() + "/" + deviceId + "/" + suffix;
    }

    /**
     * {@code deviceId} 가 비어 있으면 발행을 막는다.
     *
     * <p>★ <b>막지 않으면 {@code robot/null/estop} 으로 나간다.</b> 자바 문자열 연결이
     * {@code null} 을 {@code "null"} 로 바꿔 주기 때문에 토픽이 조용히 만들어지고,
     * 브로커는 그런 토픽도 그냥 받아 준다 — <b>발행은 성공으로 찍히고 아무도 듣지 않는다.</b>
     * 폐기된 {@code cmd} 토픽에 정지를 쏘던 사고(TODO.md A-20)와 정확히 같은 모양이다.
     *
     * <p>{@code deviceId} 가 없는 로봇은 등록 필수화 이전에 만들어진 것들이다.
     * 영상·조종·감지가 애초에 안 되는 상태라, 여기서 실패하는 게 맞다.
     */
    private void requireRoutableTopic(String topic) throws MqttException {
        if (topic.contains("/null/") || topic.contains("//")) {
            log.error("MQTT 발행 취소 — deviceId 가 비어 토픽을 만들 수 없다: topic={}."
                    + " 이 로봇은 장치 ID 가 등록되지 않았다(로봇 수정에서 채울 것).", topic);
            throw new MqttException(MqttException.REASON_CODE_CLIENT_EXCEPTION);
        }
    }

    private void logDriveFailure(String deviceId, MqttException e) {
        long now = System.currentTimeMillis();
        if (now - lastDriveFailureLoggedAt < DRIVE_LOG_INTERVAL_MS) {
            return;
        }
        lastDriveFailureLoggedAt = now;
        log.warn("주행 명령 발행 실패 (워치독이 로봇을 정지시킨다): deviceId={} broker={} {}",
                deviceId, brokerLabel(), describe(e));
    }

    /** E-stop 페이로드. 값이 하나뿐이라도 객체로 보낸다 — 나중에 사유·발신자를 붙이기 쉽다. */
    private record EstopPayload(boolean estop) {}

    /**
     * 영상 송출 지시 페이로드 (LIVEKIT_SYNC.md 5.1).
     *
     * <p>START 는 입장권을 함께 싣는다. STOP 은 {@code {"action":"STOP"}} 하나뿐이라
     * {@code NON_NULL} 로 나머지 필드를 통째로 뺀다 — 라파가 STOP 에서 빈 문자열을
     * 파싱하려다 터지지 않게.
     *
     * <p><b>{@code identity} 는 싣지 않는다.</b> JWT 의 {@code sub} 에 이미 들어 있고
     * LiveKit SDK 가 거기서 읽어간다 — 접속에 쓰이지 않는 값이다.
     * 반면 {@code room} 은 남긴다: 라파가 자기 {@code ROBOT_UID} 와 대조해
     * <b>"START 는 robot-001 토픽으로 받았는데 토큰은 robot-002 방"</b> 인 설정 착오를
     * 부팅 때 잡을 수 있다. 그 착오는 에러 없이 "영상이 안 나온다" 로만 보인다.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record StreamPayload(String action, String token, String wsUrl, String room) {

        static StreamPayload stop() {
            return new StreamPayload(StreamAction.STOP.name(), null, null, null);
        }
    }

    /** 라파에게 보내는 송출 지시. 문자열이 그대로 페이로드에 들어가므로 이름을 바꾸면 계약이 깨진다. */
    public enum StreamAction { START, STOP }
}
