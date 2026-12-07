package com.waildscope.backend.global.storage;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * <b>이 테스트가 네트워크를 안 쓴다는 것 자체가 요점이다.</b>
 * presign 은 로컬 HMAC 서명이라 가짜 자격증명으로도 진짜 모양의 URL 이 나온다 —
 * "URL 을 많이 만들면 AWS 호출 때문에 느려진다" 는 걱정에 근거가 없다는 증거다.
 */
class ImageUrlResolverTest {

    private static final String BUCKET = "waildscope-detections";
    private static final String KEY = "observations/device_id=JIRI-CAM-01/date=2026-06-15/abc/01.jpg";

    /** 실제 AWS 에 붙지 않는다. 서명 계산에 쓸 값이 있으면 그만이다. */
    private static S3Presigner offlinePresigner() {
        return S3Presigner.builder()
                .region(Region.AP_NORTHEAST_2)
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create("test-access-key", "test-secret-key")))
                .build();
    }

    private static ImageUrlResolver enabled(long ttlSeconds) {
        return new ImageUrlResolver(Optional.of(offlinePresigner()), BUCKET, ttlSeconds);
    }

    private static ImageUrlResolver disabled() {
        return new ImageUrlResolver(Optional.empty(), "", 900);
    }

    @Test
    @DisplayName("객체 키를 서명된 URL 로 바꾼다")
    void signsKey() {
        String url = enabled(900).resolve(KEY);

        assertThat(url)
                .startsWith("https://" + BUCKET + ".s3.ap-northeast-2.amazonaws.com/")
                .contains("X-Amz-Algorithm=AWS4-HMAC-SHA256")
                .contains("X-Amz-Signature=")
                .contains("X-Amz-Expires=900");
    }

    /**
     * ★ 이게 캐시를 둔 이유다. URL 이 매번 달라지면 브라우저가 같은 이미지를 계속 다시 받는다.
     * 서명에 초 단위 타임스탬프가 들어가므로, 캐시가 없으면 이 단정이 깨진다.
     */
    @Test
    @DisplayName("같은 키는 같은 URL 을 준다 — 브라우저 캐시가 살아야 한다")
    void sameKeyGivesSameUrl() {
        ImageUrlResolver resolver = enabled(900);

        assertThat(resolver.resolve(KEY)).isEqualTo(resolver.resolve(KEY));
    }

    @Test
    @DisplayName("다른 키는 다른 URL 이다")
    void differentKeysDiffer() {
        ImageUrlResolver resolver = enabled(900);

        assertThat(resolver.resolve(KEY)).isNotEqualTo(resolver.resolve("other/02.jpg"));
    }

    /** 꺼져 있어도 더미 데이터(picsum 전체 주소)가 그대로 보여야 프론트가 작업할 수 있다. */
    @Test
    @DisplayName("S3 가 꺼져 있으면 저장된 값을 그대로 돌려준다")
    void passThroughWhenDisabled() {
        assertThat(disabled().resolve("https://picsum.photos/seed/1/600/400"))
                .isEqualTo("https://picsum.photos/seed/1/600/400");
    }

    /** 빈 문자열을 주면 프론트가 깨진 img 를 그린다. null 이어야 "이미지 없음" 으로 분기한다. */
    @Test
    @DisplayName("키가 없으면 null 이다")
    void nullKeyGivesNull() {
        assertThat(enabled(900).resolve(null)).isNull();
        assertThat(enabled(900).resolve("   ")).isNull();
        assertThat(disabled().resolve(null)).isNull();
    }

    @Test
    @DisplayName("TTL 설정이 URL 에 반영된다")
    void ttlIsApplied() {
        assertThat(enabled(300).resolve(KEY)).contains("X-Amz-Expires=300");
    }
}
