package com.waildscope.backend.global.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * application.yaml 의 app.* 설정 바인딩.
 */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        Jwt jwt,
        Google google,
        Cookie cookie,
        Cors cors,
        Mqtt mqtt,
        LiveKit livekit
) {

    /**
     * 실시간 주행. 서버는 <b>입장 토큰만 발급</b>하고 조종 명령 경로에는 없다
     * (정본은 docs/LIVEKIT_SYNC.md).
     *
     * @param deviceTokenTtlSeconds 라파·젯슨용. 길게 잡되 <b>만료 전 갱신 루프가 장치 쪽에 있어야</b> 한다.
     *                              LiveKit 토큰은 입장 시점에만 검증되므로 연결 유지 중에는
     *                              만료돼도 안 끊기지만, 재접속할 때 새 토큰이 필요하다.
     * @param viewerTokenTtlSeconds 시청자용. <b>짧게 둔다</b> — 조종권을 회수해도 이미 발급된
     *                              토큰은 스스로 사라지지 않는다. 실시간 강등
     *                              ({@code updateParticipant})이 실패했을 때의 2차 방어선이다.
     */
    public record LiveKit(
            String apiKey,
            String apiSecret,
            String wsUrl,
            long deviceTokenTtlSeconds,
            long viewerTokenTtlSeconds
    ) {}
    public record Jwt(
            String secret,
            long accessTokenValiditySeconds,
            long refreshTokenValiditySeconds
    ) {}

    public record Google(String clientId) {}

    public record Cookie(
            String refreshTokenName,
            boolean secure,
            String sameSite,
            String domain,
            String path
    ) {}

    public record Cors(List<String> allowedOrigins) {}

    /**
     * 로봇 제어 MQTT. 브로커는 중계소이고 Spring 이 발행자다.
     *
     * @param clientId    브로커에 등록되는 이 서버의 이름. <b>인스턴스마다 달라야 한다</b> —
     *                    같은 clientId 로 둘이 붙으면 브로커가 앞선 연결을 끊어 서로 밀어내는
     *                    무한 재연결이 된다. 비워 두면 실행마다 임의 접미사를 붙인다.
     * @param iotEndpoint <b>비어 있지 않으면 AWS IoT Core 모드</b>다. {@code brokerUrl}·
     *                    {@code username}·{@code password} 는 무시되고 SigV4 서명으로 붙는다
     *                    (IoT Core 는 아이디/비밀번호 인증을 지원하지 않는다).
     *                    별도 on/off 플래그를 두지 않은 이유는 "켰는데 주소가 없다"는 상태를
     *                    만들지 않기 위해서다 — 주소의 유무가 곧 스위치다.
     *                    값은 {@code aws iot describe-endpoint --endpoint-type iot:Data-ATS} 의
     *                    호스트명만 넣는다 (스킴·포트·경로 없이).
     * @param region      IoT 엔드포인트의 리전. 서명 scope 에 들어가므로 <b>엔드포인트 주소의
     *                    리전과 반드시 같아야 한다</b> — 다르면 서명이 안 맞아 403 이다.
     */
    public record Mqtt(
            String brokerUrl,
            String clientId,
            String username,
            String password,
            String topicPrefix,
            String iotEndpoint,
            String region
    ) {
        /** AWS IoT Core 로 붙는가. 엔드포인트가 설정돼 있으면 그렇다. */
        public boolean awsIot() {
            return iotEndpoint != null && !iotEndpoint.isBlank();
        }
    }
}
