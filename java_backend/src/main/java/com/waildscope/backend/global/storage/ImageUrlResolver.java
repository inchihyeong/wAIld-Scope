package com.waildscope.backend.global.storage;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

import java.time.Duration;
import java.util.Optional;

/**
 * S3 객체 키 → 브라우저가 열 수 있는 presigned GET URL.
 *
 * <p>버킷은 <b>퍼블릭 접근 차단</b>이라 저장된 키만으로는 이미지를 볼 수 없다.
 * 팀 권한을 확인한 뒤 <b>그때 서명한 URL</b>을 만들어 준다.
 *
 * <h2>왜 캐시가 있나 — AWS 호출을 아끼려는 게 아니다</h2>
 * presign 은 로컬 HMAC 계산이라 네트워크를 안 탄다. 몇백 개를 만들어도 밀리초다.
 * <b>진짜 비용은 URL 이 매번 달라지는 것이다.</b> 서명에 {@code X-Amz-Date} 와
 * {@code X-Amz-Signature} 가 들어가서, 같은 이미지라도 요청할 때마다 문자열이 바뀐다.
 * 브라우저는 다른 리소스로 보고 <b>이미지를 처음부터 다시 받는다</b> —
 * 목록을 새로고침할 때마다 20장을 재다운로드하고 S3 GET 요금도 그만큼 나간다.
 *
 * <p>그래서 키별로 URL 문자열을 잠깐 고정한다. 같은 이미지에 같은 URL 이 나가면
 * 브라우저 캐시가 산다.
 *
 * <p><b>캐시 수명을 TTL 의 절반으로 둔다.</b> 꽉 채워 캐싱하면 만료 직전 URL 을 받은
 * 사용자는 이미지가 바로 깨진다. 절반으로 두면 <b>손에 쥔 URL 은 최소 TTL/2 만큼 유효</b>하다.
 *
 * <h2>꺼져 있을 때</h2>
 * {@code app.s3.enabled=false} 면 저장된 값을 <b>그대로 돌려준다</b>.
 * 더미 데이터의 {@code picsum.photos} 주소가 살아 있어 프론트가 AWS 없이 화면을 만든다.
 */
@Component
public class ImageUrlResolver {

    /** 팀 하나가 한 화면에서 보는 이미지 수를 크게 웃도는 값. 메모리 상한 역할만 한다. */
    private static final int MAX_CACHED_URLS = 10_000;

    private final S3Presigner presigner;
    private final String bucket;
    private final Duration ttl;
    private final Cache<String, String> urlCache;

    public ImageUrlResolver(Optional<S3Presigner> presigner,
                            @Value("${app.s3.bucket:}") String bucket,
                            @Value("${app.s3.presign-ttl-seconds:900}") long presignTtlSeconds) {
        this.presigner = presigner.orElse(null);
        this.bucket = bucket;
        this.ttl = Duration.ofSeconds(presignTtlSeconds);
        this.urlCache = Caffeine.newBuilder()
                .maximumSize(MAX_CACHED_URLS)
                .expireAfterWrite(this.ttl.dividedBy(2))
                .build();
    }

    /**
     * @param imageKey DB 에 저장된 S3 객체 키. {@code null} 이면 {@code null} 을 돌려준다 —
     *                 이미지가 없는 관측이 있을 수 있고, 그때 빈 문자열을 주면
     *                 프론트가 깨진 {@code <img>} 를 그린다.
     */
    public String resolve(String imageKey) {
        if (imageKey == null || imageKey.isBlank()) {
            return null;
        }
        if (presigner == null) {
            // 패스스루. 더미 데이터의 완전한 URL 이 그대로 나간다.
            return imageKey;
        }
        return urlCache.get(imageKey, this::presign);
    }

    private String presign(String imageKey) {
        GetObjectPresignRequest request = GetObjectPresignRequest.builder()
                .signatureDuration(ttl)
                .getObjectRequest(GetObjectRequest.builder()
                        .bucket(bucket)
                        .key(imageKey)
                        .build())
                .build();

        return presigner.presignGetObject(request).url().toString();
    }
}
