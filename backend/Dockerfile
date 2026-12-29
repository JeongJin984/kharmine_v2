# syntax=docker/dockerfile:1
# api(core)·admin·worker·mcp 이미지를 한 번의 빌드 단계에서 만든다. 대상은 --target으로 고른다.

FROM eclipse-temurin:21.0.13.1_2-jdk AS build
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.gradle \
    sh ./gradlew --no-daemon :core:bootJar :admin:bootJar :worker:bootJar :mcp:bootJar

FROM eclipse-temurin:21.0.13.1_2-jre AS runtime
RUN useradd --system --uid 10001 --no-create-home kharmine
USER kharmine
WORKDIR /app
# 힙이 모자라면 일부 스레드만 죽은 채 남지 않게 바로 끝낸다. 다시 띄우는 것은 실행 환경의 몫이다.
# BATCH_* 시각이 JVM 기본 시간대로 저장되므로 UTC로 고정한다 (DB 9.2).
ENTRYPOINT ["java", "-Duser.timezone=UTC", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/app.jar"]

FROM runtime AS api
COPY --from=build /src/core/build/libs/app.jar /app/app.jar
EXPOSE 8080

FROM runtime AS admin
COPY --from=build /src/admin/build/libs/app.jar /app/app.jar
EXPOSE 8081

FROM runtime AS mcp
COPY --from=build /src/mcp/build/libs/app.jar /app/app.jar
EXPOSE 8082

FROM runtime AS worker
COPY --from=build /src/worker/build/libs/app.jar /app/app.jar
