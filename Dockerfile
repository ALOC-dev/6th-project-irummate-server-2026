# syntax=docker/dockerfile:1
FROM eclipse-temurin:21-jdk AS builder
WORKDIR /workspace

# Gradle 버전은 저장소의 Wrapper 한 곳에서 관리한다.
COPY --chmod=0755 gradlew ./
COPY gradle/wrapper/ gradle/wrapper/
COPY build.gradle settings.gradle ./
COPY src/main/ src/main/

RUN --mount=type=cache,id=irummate-gradle,target=/root/.gradle,sharing=locked \
    ./gradlew --no-daemon --build-cache bootJar

# 의존성과 애플리케이션을 분리해 코드 변경 시에도 라이브러리 레이어를 재사용한다.
RUN mv build/libs/*.jar app.jar && \
    java -Djarmode=tools -jar app.jar extract --layers --destination layers

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN apk add --no-cache curl && addgroup -S app && adduser -S app -G app

COPY --from=builder /workspace/layers/dependencies/ ./
COPY --from=builder /workspace/layers/spring-boot-loader/ ./
COPY --from=builder /workspace/layers/snapshot-dependencies/ ./
COPY --from=builder /workspace/layers/application/ ./

USER app
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
