package com.waildscope.backend.domain.control.mqtt;

import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;

/**
 * AWS IoT Core 에 <b>인증서 없이</b> 붙기 위한 SigV4 presigned WebSocket URL 생성기.
 *
 * <p><b>왜 인증서를 안 쓰는가.</b> IoT Core 의 기본 인증은 X.509 상호 TLS 지만,
 * 그건 <b>장치용</b>이다 — 라파·젯슨처럼 AWS 자격증명을 안전하게 들고 있을 수 없는 쪽 얘기다.
 * 서버는 EC2 인스턴스 역할로 이미 자격증명을 받고 있으므로(SQS·S3 가 그렇게 돌고 있다)
 * SigV4 로 서명하면 된다. <b>서버에 개인키 파일이 아예 생기지 않는 게 이 방식의 값어치다</b> —
 * 이미지에 굽거나 시크릿으로 마운트하거나 만료 때 교체할 것이 없다.
 *
 * <p>서명은 AWS 를 호출하지 않는다. 갖고 있는 키로 로컬에서 HMAC 만 돌린다(S3 presign 과 같다).
 *
 * <p>⚠️ <b>이 URL 은 매 연결마다 새로 만들어야 한다.</b> 서명에 시각이 들어가 있어 만료되고,
 * 만료된 URL 로는 재연결이 <b>영원히</b> 실패한다. Paho 의 automaticReconnect 는 처음 받은
 * URL 을 그대로 재사용하므로 IoT 모드에서는 꺼야 한다 ({@link RobotCommandPublisher} 참고).
 *
 * <h2>★ 서명은 Paho 가 "실제로 보내는" 요청과 맞아야 한다</h2>
 * canonical request 는 우리가 만들지만 실제 HTTP 요청은 Paho 가 만든다. <b>둘이 한 글자라도
 * 다르면 403 이다.</b> 지금까지 밟은 자리가 셋이다:
 * <ul>
 *   <li>{@code host} 에 <b>포트({@code :443})</b> — Paho 가 붙여 보낸다 ({@link #WSS_PORT})</li>
 *   <li>{@code X-Amz-Security-Token} 은 <b>서명한 뒤에</b> 붙인다 — canonical query 에 넣으면 403</li>
 *   <li>서비스 이름이 {@code iot} 가 아니라 {@code iotdevicegateway}</li>
 * </ul>
 *
 * <p>셋 다 증상이 <b>403 하나뿐</b>이고 IAM 권한 부족과 구분되지 않는다.
 * <b>IoT 로그의 {@code principalId} 가 {@code null} 이면 서명 문제다</b> —
 * 인증에서 막혀 정책 평가에 도달조차 못 한 상태다.
 *
 * <p>🟡 <b>장기적으로는 이 클래스를 지우는 게 맞다.</b> 서버는 발행만 하므로
 * {@code IotDataPlaneClient.publish()}(AWS SDK)를 쓰면 서명을 직접 만들 이유가 없다.
 * SigV4 를 손으로 구현하는 건 위 셋 같은 함정을 계속 떠안는 일이다.
 */
final class AwsIotPresigner {

    /** IoT 데이터 평면의 서비스 이름. `iot` 가 아니다 — 틀리면 서명이 안 맞아 403 이 난다. */
    private static final String SERVICE = "iotdevicegateway";
    private static final String ALGORITHM = "AWS4-HMAC-SHA256";
    /** IoT Core 의 MQTT-over-WebSocket 경로. 고정값이다. */
    static final String PATH = "/mqtt";

    /**
     * ★ <b>서명하는 {@code host} 에 포트를 반드시 붙인다.</b> 빼면 403
     * {@code SECURITY_TOKEN_SIGNATURE_MISMATCH} 가 난다 — 실제로 밟았다.
     *
     * <p>SigV4 는 canonical request 의 헤더가 <b>서버가 실제로 받은 것과 같아야</b> 서명이 맞는다.
     * 그런데 Paho 1.2.5 의 {@code WebSocketHandshake} 는 이렇게 보낸다:
     * <pre>
     *   if (port != 80) { "Host: " + host + ":" + port }   // 443 도 여기 걸린다
     *   else            { "Host: " + host }
     * </pre>
     * {@code wss://} URL 에 포트를 안 적어도 {@code WebSocketSecureNetworkModuleFactory} 가
     * {@code 443} 으로 채우므로, 나가는 헤더는 항상 {@code Host: <endpoint>:443} 이다.
     * 우리가 포트 없이 서명하면 AWS 가 계산한 값과 달라 <b>인증 자체가 실패</b>한다.
     *
     * <p>⚠️ 증상이 IAM 권한 부족과 똑같이 403 이라 정책만 들여다보게 된다.
     * 구분법: IoT 로그의 {@code principalId} 가 {@code null} 이면 <b>인증에서 막힌 것</b>이라
     * 정책 평가에 도달조차 못 한 상태다. 권한 문제라면 주체는 식별된다.
     *
     * <p>URL 에는 포트를 붙이지 않는다 — Paho 가 알아서 443 을 쓴다. 서명만 맞춰 주면 된다.
     */
    private static final int WSS_PORT = 443;
    /** 빈 본문의 SHA-256. GET 이라 본문이 없다. */
    private static final String EMPTY_PAYLOAD_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    /**
     * URL 유효 시간. <b>접속을 개시할 때만 쓰이고 연결 유지에는 관여하지 않는다</b> —
     * 붙고 나면 이 시간이 지나도 안 끊긴다. 그래서 짧게 잡는다.
     * 만들자마자 바로 접속하므로 5분이면 충분하고, 새어 나갔을 때 노출 시간이 준다.
     */
    private static final long EXPIRES_SECONDS = 300;

    private static final DateTimeFormatter AMZ_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DATE_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private final String endpoint;
    private final String region;
    private final AwsCredentialsProvider credentialsProvider;
    private final Clock clock;

    AwsIotPresigner(String endpoint, String region, AwsCredentialsProvider credentialsProvider, Clock clock) {
        this.endpoint = endpoint;
        this.region = region;
        this.credentialsProvider = credentialsProvider;
        this.clock = clock;
    }

    /**
     * 접속용 서명 URL 을 만든다. {@code wss://{endpoint}/mqtt?X-Amz-...}
     *
     * <p>자격증명은 매번 provider 에게 다시 묻는다. EC2 인스턴스 역할의 임시 자격증명은
     * 몇 시간마다 회전하는데, <b>한 번 받아 캐시해 두면 회전 이후 전부 실패한다.</b>
     * provider 자체가 캐시를 갖고 있으므로 매번 물어도 비용은 없다.
     */
    String presign() {
        AwsCredentials credentials = credentialsProvider.resolveCredentials();
        Instant now = clock.instant();
        String amzDate = AMZ_DATE.format(now);
        String dateStamp = DATE_STAMP.format(now);
        String scope = dateStamp + "/" + region + "/" + SERVICE + "/aws4_request";

        // 쿼리 파라미터는 이름 순으로 정렬돼 있어야 한다. 아래 순서가 이미 사전순이다.
        String canonicalQuery = "X-Amz-Algorithm=" + ALGORITHM
                + "&X-Amz-Credential=" + urlEncode(credentials.accessKeyId() + "/" + scope)
                + "&X-Amz-Date=" + amzDate
                + "&X-Amz-Expires=" + EXPIRES_SECONDS
                + "&X-Amz-SignedHeaders=host";

        // ★ Paho 가 실제로 보내는 헤더와 글자 그대로 같아야 한다 (WSS_PORT 주석 참고).
        String hostHeader = endpoint + ":" + WSS_PORT;

        String canonicalRequest = String.join("\n",
                "GET",
                PATH,
                canonicalQuery,
                "host:" + hostHeader,
                "",                      // 헤더 블록의 끝을 알리는 빈 줄
                "host",
                EMPTY_PAYLOAD_SHA256);

        String stringToSign = String.join("\n",
                ALGORITHM,
                amzDate,
                scope,
                hex(sha256(canonicalRequest)));

        byte[] signingKey = hmac(hmac(hmac(hmac(
                ("AWS4" + credentials.secretAccessKey()).getBytes(StandardCharsets.UTF_8), dateStamp),
                region), SERVICE), "aws4_request");

        StringBuilder url = new StringBuilder("wss://").append(endpoint).append(PATH)
                .append('?').append(canonicalQuery)
                .append("&X-Amz-Signature=").append(hex(hmac(signingKey, stringToSign)));

        if (credentials instanceof AwsSessionCredentials session) {
            // ★ 세션 토큰은 서명한 "뒤에" 붙인다 (AWS IoT 규약).
            //   canonical request 에 넣으면 서명이 안 맞아 403 이 난다.
            //   EC2 인스턴스 역할·STS 자격증명이면 항상 이 분기를 탄다.
            url.append("&X-Amz-Security-Token=").append(urlEncode(session.sessionToken()));
        }
        return url.toString();
    }

    /**
     * RFC 3986 퍼센트 인코딩. {@code URLEncoder} 는 폼 인코딩이라 그대로 쓰면 서명이 어긋난다 —
     * 공백을 {@code +} 로 바꾸고 {@code *} 를 안 건드리며 {@code ~} 를 불필요하게 인코딩한다.
     */
    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~");
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 을 쓸 수 없다", e);
        }
    }

    private static byte[] hmac(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 을 쓸 수 없다", e);
        }
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }
}
