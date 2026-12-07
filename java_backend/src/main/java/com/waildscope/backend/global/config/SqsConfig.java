package com.waildscope.backend.global.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;

import java.net.URI;

/**
 * 감지 수신용 SQS 클라이언트.
 *
 * <p>{@code app.sqs.enabled=false}(기본)면 빈 자체를 만들지 않는다.
 * 로컬 개발·테스트에서 AWS 자격증명 없이도 앱이 떠야 하기 때문이다.
 *
 * <p>자격증명은 {@link DefaultCredentialsProvider} 체인을 그대로 쓴다
 * (환경변수 → 프로파일 → EC2/ECS 인스턴스 롤). <b>키를 코드나 yaml 에 박지 않는다</b> —
 * 운영에서는 인스턴스 롤로 들어오는 게 정상이고, 그때 설정에 키가 남아 있으면 그걸 먼저 집는다.
 */
@Configuration
@ConditionalOnProperty(name = "app.sqs.enabled", havingValue = "true")
public class SqsConfig {

    @Bean(destroyMethod = "close")
    SqsClient sqsClient(@Value("${app.sqs.region}") String region,
                        @Value("${app.sqs.endpoint:}") String endpoint) {
        var builder = SqsClient.builder()
                .region(Region.of(region))
                .credentialsProvider(DefaultCredentialsProvider.create());

        // 비어 있으면 실제 AWS. LocalStack 같은 테스트 더블을 붙일 때만 채운다.
        if (!endpoint.isBlank()) {
            builder.endpointOverride(URI.create(endpoint));
        }
        return builder.build();
    }
}
