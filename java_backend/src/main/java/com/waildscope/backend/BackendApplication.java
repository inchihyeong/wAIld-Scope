package com.waildscope.backend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.TimeZone;

// @EnableScheduling: 만료된 시청 세션 정리(StreamSessionCleaner).
// 없으면 @Scheduled 가 에러 없이 그냥 안 돈다 — 브라우저를 강제 종료한 세션이
// 영영 "시청 중"으로 남아 로봇이 계속 송출한다.
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class BackendApplication {

	public static void main(String[] args) {
		// 시각은 전부 UTC 로 통일한다 (TODO.md A-8).
		// 이걸 빼면 LocalDateTime.now() 가 KST 를 만들어 DB(UTC)와 9시간 어긋난다.
		// JDBC 드라이버가 초기화되기 전이어야 하므로 run() 앞에 둔다.
		TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
		SpringApplication.run(BackendApplication.class, args);
	}

}
