package com.waildscope.backend.global.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * 감지 이미지용 presigner.
 *
 * <p>{@code app.s3.enabled=false}(기본)면 빈을 만들지 않는다. SQS 와 같은 이유로,
 * 로컬 개발·테스트가 AWS 자격증명 없이도 떠야 한다.
 *
 * <p><b>{@link S3Presigner} 는 네트워크를 쓰지 않는다.</b> 갖고 있는 자격증명으로
 * SigV4 서명을 로컬에서 계산할 뿐이라 오프라인에서도 URL 이 만들어진다.
 * 그래서 이 빈을 만드는 것 자체로는 AWS 에 붙지 않는다.
 *
 * <p>⚠️ <b>대신 서명한 주체에게 실제 권한이 없으면, URL 은 멀쩡히 발급되고
 * 브라우저가 S3 에 붙는 순간에야 403 이 난다.</b> 서버 로그에는 아무것도 안 남는다.
 * 이 서버의 IAM 에 {@code s3:GetObject} 가 있어야 한다
 * (지금은 SQS 3개 액션만 있다 — `CORE_AI_SYNC.md` 3.1).
 */
@Configuration
@ConditionalOnProperty(name = "app.s3.enabled", havingValue = "true")
public class S3Config {

    @Bean(destroyMethod = "close")
    S3Presigner s3Presigner(@Value("${app.s3.region}") String region) {
        return S3Presigner.builder()
                .region(Region.of(region))
                // 키를 코드·yaml 에 박지 않는다. 운영은 인스턴스 롤로 들어오는 게 정상이다.
                .credentialsProvider(DefaultCredentialsProvider.create())
                .build();
    }
}
