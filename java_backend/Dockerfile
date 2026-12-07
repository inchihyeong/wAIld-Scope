# syntax=docker/dockerfile:1.7

# =========================================================
# Build stage
# =========================================================
FROM eclipse-temurin:17-jdk-jammy AS build

WORKDIR /app

# Gradle Wrapper와 빌드 설정을 먼저 복사한다.
# 소스 코드만 변경됐을 때 의존성 다운로드 레이어를 재사용할 수 있다.
COPY --chmod=0755 gradlew ./gradlew
COPY gradle/ ./gradle/
COPY settings.gradle build.gradle ./

# Gradle Wrapper 및 프로젝트 의존성 사전 다운로드
# build.gradle 또는 Gradle 버전이 바뀌지 않으면 이 레이어가 재사용된다.
RUN ./gradlew dependencies \
    --no-daemon \
    --stacktrace

# 변경 빈도가 높은 소스 코드는 마지막에 복사한다.
COPY src/ ./src/

# 테스트는 GitLab의 test job에서 수행하므로 이미지 빌드에서는 제외한다.
RUN set -eux; \
    ./gradlew bootJar \
        --no-daemon \
        --build-cache \
        --stacktrace \
        -x test; \
    JAR_FILE="$(find build/libs \
        -maxdepth 1 \
        -type f \
        -name '*.jar' \
        ! -name '*-plain.jar' \
        -print \
        -quit)"; \
    test -n "${JAR_FILE}"; \
    test -f "${JAR_FILE}"; \
    cp "${JAR_FILE}" /app/app.jar


# =========================================================
# Runtime stage
# =========================================================
FROM eclipse-temurin:17-jre-jammy AS runtime

WORKDIR /app

# 고정 UID/GID를 사용하는 비루트 계정
RUN groupadd \
        --system \
        --gid 1001 \
        appgroup \
    && useradd \
        --system \
        --uid 1001 \
        --gid appgroup \
        --no-create-home \
        --shell /usr/sbin/nologin \
        appuser

COPY --from=build \
    --chown=1001:1001 \
    /app/app.jar \
    /app/app.jar

USER 1001:1001

EXPOSE 8080

STOPSIGNAL SIGTERM

ENTRYPOINT ["java", "-jar", "/app/app.jar"]