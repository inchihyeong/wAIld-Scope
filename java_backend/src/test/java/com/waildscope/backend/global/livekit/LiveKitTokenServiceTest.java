package com.waildscope.backend.global.livekit;

import com.waildscope.backend.domain.robot.vo.DeviceType;
import com.waildscope.backend.global.config.AppProperties;
import com.waildscope.backend.global.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 토큰 발급은 <b>네트워크를 쓰지 않는다</b> — 시크릿으로 JWT 에 서명할 뿐이라
 * 가짜 키로도 진짜 모양의 토큰이 나온다. 그래서 여기서 전부 검증할 수 있다.
 *
 * <p>검증 대상은 <b>권한 플래그와 만료 시각</b>이다. 둘 다 틀려도 예외가 안 나고,
 * 라파·프론트가 붙고 나서야 "영상이 안 나온다" 로만 드러난다.
 */
class LiveKitTokenServiceTest {

    /** ★ 룸·identity 의 기준은 deviceId 다 (2026-08-04, robotUid 에서 변경). */
    private static final String DEVICE_ID = "JIRI-CAM-01";
    private static final long DEVICE_TTL = 3600;
    private static final long VIEWER_TTL = 180;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private static LiveKitTokenService service() {
        return new LiveKitTokenService(props("test-key", "test-secret-at-least-32-characters"));
    }

    private static AppProperties props(String key, String secret) {
        return new AppProperties(null, null, null, null, null,
                new AppProperties.LiveKit(key, secret, "wss://test.livekit.cloud",
                        DEVICE_TTL, VIEWER_TTL));
    }

    /** JWT 는 서명만 확인 못 할 뿐 payload 는 누구나 읽는다. 여기선 그게 유용하다. */
    private JsonNode payloadOf(String jwt) {
        String payload = jwt.split("\\.")[1];
        byte[] decoded = Base64.getUrlDecoder().decode(payload);
        return objectMapper.readTree(new String(decoded, StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("장치 토큰은 발행만 하고 구독은 못 한다 - 키가 새도 영상이 안 샌다")
    void deviceTokenCannotSubscribe() {
        LiveKitToken token = service().issueDeviceToken(DEVICE_ID, DeviceType.PI);

        JsonNode video = payloadOf(token.token()).get("video");
        assertThat(video.get("roomJoin").asBoolean()).isTrue();
        assertThat(video.get("room").asString()).isEqualTo(DEVICE_ID);
        assertThat(video.get("canPublish").asBoolean()).isTrue();
        assertThat(video.get("canPublishData").asBoolean()).isTrue();
        assertThat(video.get("canSubscribe").asBoolean()).isFalse();
    }

    /**
     * ★ 룸 이름은 deviceId 그대로다. 접두사를 붙이거나 robotUid 를 쓰면
     * 라파·프론트와 다른 방에 들어가는데 에러는 안 난다.
     */
    @Test
    @DisplayName("룸 이름은 deviceId 그대로다")
    void roomNameIsDeviceIdAsIs() {
        assertThat(service().issueDeviceToken(DEVICE_ID, DeviceType.PI).room())
                .isEqualTo("JIRI-CAM-01");
        assertThat(service().issueViewerToken(DEVICE_ID, 7L, true).room())
                .isEqualTo("JIRI-CAM-01");
    }

    /**
     * ★ deviceId 는 nullable 이라 안 채운 로봇이 있을 수 있다. 빈 값으로 룸을 만들면
     * 모든 로봇이 같은 방("")에 들어가 남의 영상이 섞인다 - 등록·수정에서 막지만
     * 여기가 마지막 방어선이다.
     */
    @Test
    @DisplayName("★ deviceId 가 비면 토큰을 내주지 않는다 - 빈 룸 이름은 전부 같은 방이 된다")
    void rejectsBlankDeviceId() {
        assertThatThrownBy(() -> service().issueDeviceToken(null, DeviceType.PI))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service().issueDeviceToken("  ", DeviceType.PI))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service().issueViewerToken(null, 7L, true))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("identity 는 장치 종류로 갈린다 - 프론트가 이걸로 트랙을 구분한다")
    void identityPerDeviceType() {
        assertThat(service().issueDeviceToken(DEVICE_ID, DeviceType.PI).identity())
                .isEqualTo("JIRI-CAM-01-drive");
        assertThat(service().issueDeviceToken(DEVICE_ID, DeviceType.JETSON).identity())
                .isEqualTo("JIRI-CAM-01-vision");
    }

    /** canPublishData 가 곧 조종 락이다. 여기가 틀리면 관전자가 로봇을 몬다. */
    @Test
    @DisplayName("조종권이 없으면 canPublishData 가 false 다")
    void viewerWithoutControlCannotPublishData() {
        JsonNode video = payloadOf(service().issueViewerToken(DEVICE_ID, 7L, false).token()).get("video");

        assertThat(video.get("canSubscribe").asBoolean()).isTrue();
        assertThat(video.get("canPublish").asBoolean()).isFalse();
        assertThat(video.get("canPublishData").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("조종권이 있으면 canPublishData 가 true 다")
    void viewerWithControlCanPublishData() {
        JsonNode video = payloadOf(service().issueViewerToken(DEVICE_ID, 7L, true).token()).get("video");

        assertThat(video.get("canPublishData").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("사용자 identity 는 user-{userId} 다")
    void userIdentity() {
        assertThat(service().issueViewerToken(DEVICE_ID, 7L, false).identity()).isEqualTo("user-7");
    }

    /**
     * ★ SDK 의 ttl 단위가 밀리초라 초를 그대로 넣으면 몇 초 만에 만료된다.
     * 실제 JWT 의 exp 를 디코딩해서 못 박는다 — 단위가 바뀌면 여기서 걸린다.
     */
    @Test
    @DisplayName("만료 시각이 설정한 TTL 과 맞는다")
    void ttlIsAppliedInSeconds() {
        long now = Instant.now().getEpochSecond();

        long deviceExp = payloadOf(service().issueDeviceToken(DEVICE_ID, DeviceType.PI).token())
                .get("exp").asLong();
        long viewerExp = payloadOf(service().issueViewerToken(DEVICE_ID, 7L, false).token())
                .get("exp").asLong();

        assertThat(deviceExp - now).isBetween(DEVICE_TTL - 10, DEVICE_TTL + 10);
        assertThat(viewerExp - now).isBetween(VIEWER_TTL - 10, VIEWER_TTL + 10);
    }

    @Test
    @DisplayName("응답에 접속 주소가 같이 나간다 - 클라이언트가 하드코딩하지 않게")
    void carriesWsUrl() {
        assertThat(service().issueDeviceToken(DEVICE_ID, DeviceType.PI).wsUrl())
                .isEqualTo("wss://test.livekit.cloud");
    }

    /** 설정이 비면 기동은 되지만 발급은 막힌다. 조용히 깨진 토큰을 주는 것보다 낫다. */
    @Test
    @DisplayName("LiveKit 설정이 없으면 발급이 막힌다")
    void blocksWhenNotConfigured() {
        LiveKitTokenService notConfigured = new LiveKitTokenService(props("", ""));

        assertThatThrownBy(() -> notConfigured.issueDeviceToken(DEVICE_ID, DeviceType.PI))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("LIVEKIT_API_KEY");
    }
}
