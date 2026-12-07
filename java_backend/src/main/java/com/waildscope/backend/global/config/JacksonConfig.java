package com.waildscope.backend.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ext.javatime.deser.LocalDateTimeDeserializer;
import tools.jackson.databind.ext.javatime.ser.LocalDateTimeSerializer;
import tools.jackson.databind.module.SimpleModule;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 모든 시각을 UTC ISO-8601(`2026-07-22T01:21:44Z`)로 주고받는다. (TODO.md A-8)
 *
 * DB·JVM·MQTT 페이로드가 전부 UTC 이므로 여기서 타임존 변환은 하지 않는다.
 * 끝의 'Z'는 "이 값은 UTC"라는 표시일 뿐이고, 변환 지점을 만들지 않는 것이 이 설정의 목적이다.
 * 한국시간 표시는 브라우저가 한다.
 *
 * Spring Boot 4 = Jackson 3. JSR-310 이 core 로 통합돼 패키지가 `tools.jackson.databind.ext.javatime.*` 다
 * (2.x 의 `com.fasterxml.jackson.datatype.jsr310.*` 아님).
 */
@Configuration
public class JacksonConfig {

    /** DB 의 DATETIME 이 초 단위라 밀리초를 쓰지 않는다. 외부 팀과의 계약도 이 형식으로 맞춘다(B-1). */
    private static final DateTimeFormatter UTC_ISO =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'");

    @Bean
    SimpleModule utcDateTimeModule() {
        SimpleModule module = new SimpleModule();
        module.addSerializer(LocalDateTime.class, new LocalDateTimeSerializer(UTC_ISO));
        module.addDeserializer(LocalDateTime.class, new LocalDateTimeDeserializer(UTC_ISO));
        return module;
    }
}
