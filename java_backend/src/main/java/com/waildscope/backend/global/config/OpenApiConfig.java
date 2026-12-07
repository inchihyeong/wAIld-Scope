package com.waildscope.backend.global.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Swagger UI — http://localhost:8080/swagger-ui.html
 * <p>
 * 명세의 정본은 어디까지나 {@code docs/API_SPEC.md} 다. 여기서 만들어지는 문서는
 * <b>실제 코드가 무엇을 받고 무엇을 주는지</b>를 보여주는 용도이고, 둘이 어긋나면 문서가 이긴다.
 */
@Configuration
public class OpenApiConfig {

    private static final String BEARER = "bearerAuth";

    @Bean
    public OpenAPI openAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("waildscope API")
                        .version("v0.2")
                        .description("""
                                원격 로봇 주행 제어 + AI 동물 감지 시스템의 백엔드 API.

                                - 모든 응답은 `{success, data, error}` 봉투에 감싸인다.
                                - 모든 시각은 UTC ISO-8601(`2026-07-22T01:21:44Z`)이다.
                                - 우측 상단 **Authorize** 에 accessToken 을 넣으면 인증이 필요한 API 를 눌러볼 수 있다.
                                  (`Bearer` 는 빼고 토큰 값만 넣는다)
                                """))
                // 인증이 필요 없는 /auth/** 에도 표시되지만, 서버가 토큰을 무시하므로 문제되지 않는다
                .addSecurityItem(new SecurityRequirement().addList(BEARER))
                .components(new Components().addSecuritySchemes(BEARER,
                        new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")));
    }
}
