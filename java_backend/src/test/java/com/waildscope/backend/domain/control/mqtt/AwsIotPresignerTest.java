package com.waildscope.backend.domain.control.mqtt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SigV4 서명이 <b>Paho 가 실제로 보내는 요청</b>과 맞는지 고정한다.
 *
 * <p>여기가 틀리면 증상이 <b>403 하나뿐</b>이고 IAM 권한 부족과 구분되지 않는다.
 * 실접속으로만 알 수 있어서 배포를 한 바퀴 돌고 나서야 발견된다 — 실제로 그렇게 밟았다.
 * 그래서 서명 입력을 여기서 직접 재현해 못 박는다.
 */
class AwsIotPresignerTest {

    private static final String ENDPOINT = "a2dmikcmgxbpas-ats.iot.ap-northeast-2.amazonaws.com";
    private static final String REGION = "ap-northeast-2";
    /** 서명이 시각에 의존하므로 고정한다. 안 그러면 기대값을 만들 수 없다. */
    private static final Instant FIXED = Instant.parse("2026-08-04T01:02:03Z");

    private static AwsIotPresigner presigner(software.amazon.awssdk.auth.credentials.AwsCredentials credentials) {
        return new AwsIotPresigner(ENDPOINT, REGION,
                StaticCredentialsProvider.create(credentials),
                Clock.fixed(FIXED, ZoneOffset.UTC));
    }

    private static String signatureOf(String url) {
        int at = url.indexOf("X-Amz-Signature=");
        assertThat(at).as("서명 파라미터가 없다").isNotNegative();
        String rest = url.substring(at + "X-Amz-Signature=".length());
        int amp = rest.indexOf('&');
        return amp < 0 ? rest : rest.substring(0, amp);
    }

    /**
     * ★★ <b>이 테스트가 이 파일의 이유다.</b>
     *
     * <p>Paho 1.2.5 {@code WebSocketHandshake} 는 {@code port != 80} 이면 무조건
     * {@code Host: <host>:<port>} 를 보내고, {@code wss://} 는 포트를 안 적어도
     * {@code WebSocketSecureNetworkModuleFactory} 가 443 으로 채운다.
     * 그래서 서명하는 host 에도 {@code :443} 이 있어야 한다.
     *
     * <p>포트를 빼면 AWS 가 계산한 서명과 달라 <b>인증 자체가 실패</b>하고
     * ({@code SECURITY_TOKEN_SIGNATURE_MISMATCH}), IoT 로그의 {@code principalId} 가
     * {@code null} 로 찍힌다 — 정책 평가에 도달조차 못 한다.
     */
    @Test
    @DisplayName("★ 서명하는 host 에 :443 이 들어간다 — 빼면 403 이 나고 IAM 문제로 착각한다")
    void signsHostWithPort() {
        String url = presigner(AwsBasicCredentials.create("AKIDEXAMPLE", "secret")).presign();

        // 포트를 뺀 canonical request 로 서명하면 값이 달라져야 한다.
        // 같다면 포트가 서명에 반영되지 않았다는 뜻이다.
        String withPort = expectedSignature("secret", ENDPOINT + ":443", url);
        String withoutPort = expectedSignature("secret", ENDPOINT, url);

        assertThat(withPort).isNotEqualTo(withoutPort);
        assertThat(signatureOf(url))
                .as("Paho 는 Host: <endpoint>:443 을 보낸다. 서명도 같아야 한다")
                .isEqualTo(withPort);
    }

    /**
     * ★ 세션 토큰은 <b>서명한 뒤에</b> 붙인다 (AWS IoT 규약).
     * canonical query 에 넣으면 서명이 안 맞아 403 이다.
     */
    @Test
    @DisplayName("★ X-Amz-Security-Token 은 서명에 포함되지 않고 뒤에 붙는다")
    void appendsSessionTokenAfterSigning() {
        AwsSessionCredentials session =
                AwsSessionCredentials.create("AKIDEXAMPLE", "secret", "session-token/with+chars");

        String url = presigner(session).presign();

        assertThat(url).contains("X-Amz-Security-Token=");
        // 서명 파라미터가 토큰보다 앞에 온다 = 서명 계산에 안 들어갔다는 구조적 증거
        assertThat(url.indexOf("X-Amz-Signature=")).isLessThan(url.indexOf("X-Amz-Security-Token="));
        // RFC 3986 인코딩이라 '/' 와 '+' 가 그대로 남으면 안 된다
        assertThat(url).doesNotContain("session-token/with+chars");

        // 토큰이 없는 자격증명과 서명 자체는 같아야 한다 (토큰이 서명에 안 들어가므로)
        String plain = presigner(AwsBasicCredentials.create("AKIDEXAMPLE", "secret")).presign();
        assertThat(signatureOf(url)).isEqualTo(signatureOf(plain));
    }

    /** 서비스 이름이 `iot` 면 서명이 안 맞는다. 데이터 평면은 iotdevicegateway 다. */
    @Test
    @DisplayName("URL 의 자격증명 scope 가 iotdevicegateway 다")
    void usesDataPlaneServiceName() {
        String url = presigner(AwsBasicCredentials.create("AKIDEXAMPLE", "secret")).presign();

        assertThat(url).contains("%2Fiotdevicegateway%2Faws4_request");
        assertThat(url).startsWith("wss://" + ENDPOINT + "/mqtt?");
        // ★ URL 에는 포트를 붙이지 않는다 — Paho 가 알아서 443 을 쓴다. 서명만 맞추면 된다.
        assertThat(url).doesNotContain(":443");
    }

    /** 쿼리 파라미터는 이름 사전순이어야 서명이 맞는다. */
    @Test
    @DisplayName("canonical query 가 사전순이다")
    void queryParametersAreSorted() {
        String url = presigner(AwsBasicCredentials.create("AKIDEXAMPLE", "secret")).presign();
        String query = url.substring(url.indexOf('?') + 1);

        int algorithm = query.indexOf("X-Amz-Algorithm=");
        int credential = query.indexOf("X-Amz-Credential=");
        int date = query.indexOf("X-Amz-Date=");
        int expires = query.indexOf("X-Amz-Expires=");
        int signedHeaders = query.indexOf("X-Amz-SignedHeaders=");

        assertThat(algorithm).isLessThan(credential);
        assertThat(credential).isLessThan(date);
        assertThat(date).isLessThan(expires);
        assertThat(expires).isLessThan(signedHeaders);
    }

    /**
     * 서명을 독립적으로 다시 계산한다. presigner 구현을 그대로 베끼면 검증이 아니라
     * 자기 자신과의 비교가 되므로, <b>host 만 파라미터로 받아</b> 두 경우를 비교하는 데 쓴다.
     */
    private static String expectedSignature(String secretKey, String host, String url) {
        String query = url.substring(url.indexOf('?') + 1);
        int sigAt = query.indexOf("&X-Amz-Signature=");
        String canonicalQuery = query.substring(0, sigAt);

        String amzDate = "20260804T010203Z";
        String dateStamp = "20260804";
        String scope = dateStamp + "/" + REGION + "/iotdevicegateway/aws4_request";

        String canonicalRequest = String.join("\n",
                "GET", "/mqtt", canonicalQuery, "host:" + host, "", "host",
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");

        String stringToSign = String.join("\n",
                "AWS4-HMAC-SHA256", amzDate, scope, hex(sha256(canonicalRequest)));

        byte[] key = hmac(hmac(hmac(hmac(
                ("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8), dateStamp),
                REGION), "iotdevicegateway"), "aws4_request");
        return hex(hmac(key, stringToSign));
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] hmac(byte[] key, String data) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }
}
