package com.waildscope.backend.global.config;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 프로젝트 루트의 {@code .env} · {@code .env.local} 을 읽어 환경변수처럼 쓸 수 있게 한다.
 * <p>
 * 원래 me.paulschwarz:spring-dotenv 를 썼는데 Spring Boot 4 에서 동작하지 않는다.
 * (.env 가 조용히 무시되어 application.yaml 의 기본값으로 떨어진다 — DB 포트도, 구글 클라이언트 ID도.)
 * 라이브러리를 걷어내고 필요한 만큼만 직접 읽는다.
 *
 * <h2>우선순위</h2>
 * <pre>실제 환경변수  &gt;  .env.local  &gt;  .env  &gt;  application.yaml 기본값</pre>
 *
 * <p><b>{@code .env.local} 은 개발자 각자의 로컬 설정이다.</b> {@code .env} 가 배포 대상(RDS)을
 * 가리키고 있어도 로컬 실행·테스트는 {@code .env.local} 의 도커 MySQL 로 간다.
 * 이걸 나누기 전에는 <b>{@code ./gradlew test} 가 {@code .env} 가 가리키는 DB 에 그대로 붙었다</b> —
 * 운영 DB 를 보고 있으면 테스트가 운영에 붙는다.
 * 겹치는 키만 적으면 되고, 없는 키는 {@code .env} 값이 그대로 쓰인다.
 *
 * <p><b>실제 환경변수가 항상 이긴다.</b> 도커로 띄울 때는 env_file 로 주입된 값을 쓰므로
 * .env 파일이 컨테이너 안에 없어도 되고, 있어도 덮어쓰지 않는다.
 */
public class DotenvEnvironmentPostProcessor implements EnvironmentPostProcessor {

    private static final String PROPERTY_SOURCE_NAME = "dotenv";

    /** 뒤에 오는 파일이 앞의 값을 덮어쓴다. */
    private static final List<String> ENV_FILES = List.of(".env", ".env.local");

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, Object> values = new HashMap<>();
        for (String fileName : ENV_FILES) {
            readInto(Path.of(fileName), values);
        }

        if (!values.isEmpty()) {
            // addLast: application.yaml 의 ${VAR} 는 채우되, 실제 환경변수/커맨드라인 인자보다는 우선순위가 낮다
            environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE_NAME, values));
        }
    }

    private void readInto(Path envFile, Map<String, Object> values) {
        if (!Files.exists(envFile)) {
            return;
        }

        List<String> lines;
        try {
            lines = Files.readAllLines(envFile, StandardCharsets.UTF_8);
        } catch (IOException e) {
            // 파일을 못 읽어도 기동은 되어야 한다. 이 파일만 건너뛴다.
            return;
        }

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int eq = trimmed.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = trimmed.substring(0, eq).trim();
            String value = trimmed.substring(eq + 1).trim();
            // 따옴표로 감싼 값 처리
            if (value.length() >= 2
                    && (value.startsWith("\"") && value.endsWith("\"")
                    || value.startsWith("'") && value.endsWith("'"))) {
                value = value.substring(1, value.length() - 1);
            }
            // 실제 환경변수가 있으면 그쪽을 존중한다 (도커/CI 에서 주입한 값)
            if (System.getenv(key) == null) {
                values.put(key, value);
            }
        }
    }
}
