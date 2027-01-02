# syntax=docker/dockerfile:1
FROM eclipse-temurin:21-jdk AS builder
WORKDIR /workspace

# Gradle 버전은 저장소의 Wrapper 한 곳에서 관리한다.
COPY --chmod=0755 gradlew ./
COPY gradle/wrapper/ gradle/wrapper/
COPY build.gradle settings.gradle ./

# Gradle 의존성을 이미지 중간 레이어에 저장해 GitHub Actions 캐시로 재사용한다.
RUN ./gradlew --no-daemon resolveProductionDependencies

COPY src/main/ src/main/
RUN ./gradlew --no-daemon --build-cache bootJar

# 의존성과 애플리케이션을 분리해 코드 변경 시에도 라이브러리 레이어를 재사용한다.
RUN mv build/libs/*.jar app.jar && \
    java -Djarmode=tools -jar app.jar extract --layers --destination layers

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN apk add --no-cache curl && addgroup -S -g 10001 app && adduser -S app -G app

COPY --from=builder /workspace/layers/dependencies/ ./
COPY --from=builder /workspace/layers/spring-boot-loader/ ./
COPY --from=builder /workspace/layers/snapshot-dependencies/ ./
COPY --from=builder /workspace/layers/application/ ./

ARG BUILD_SHA=local
ENV BUILD_SHA=${BUILD_SHA}
USER app
EXPOSE 8080

# 각 버전의 이미지가 자신의 헬스체크를 보관한다. 이전 이미지 복구 시에도 호환된다.
HEALTHCHECK --interval=15s --timeout=10s --start-period=90s --retries=3 CMD \
    code=$(curl -sS --max-time 8 -o /dev/null -w '%{http_code}' http://127.0.0.1:8080/actuator/health/readiness) || exit 1; \
    echo "readiness HTTP $code"; [ "$code" = "200" ]

ENTRYPOINT ["java", "-jar", "app.jar"]
