# Build the Spring Boot executable with the project's Gradle Wrapper.
FROM eclipse-temurin:25.0.5_8-jdk-noble AS build

WORKDIR /workspace

COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle/ ./gradle/
RUN chmod +x ./gradlew

COPY src/ ./src/
# The cache mount keeps ~/.gradle (Gradle distribution + dependencies) between builds,
# so a source change no longer re-downloads everything.
# with id to avoid cache collision with other builds, and target to specify the path to cache.
RUN --mount=type=cache,id=gradle-cache-catalogue,target=/root/.gradle \
    ./gradlew --no-daemon bootJar

# Run the packaged application on a JRE-only image.
FROM eclipse-temurin:25.0.5_8-jre-noble AS runtime

WORKDIR /app

RUN groupadd --system --gid 10001 app \
    && useradd --system --uid 10001 --gid app --home-dir /app --shell /usr/sbin/nologin app

COPY --from=build --chown=app:app /workspace/build/libs/*.jar /app/app.jar

USER app
EXPOSE 8081

# Structured JSON logs on stdout ([OPS-15]).
ENV LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs

# Liveness only: a database outage must not mark the process for restart ([OPS-18], [OPS-45]).
# Uses bash's /dev/tcp, so the image needs no HTTP client.
HEALTHCHECK --interval=10s --timeout=3s --start-period=30s --retries=3 \
    CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/${SERVER_PORT:-8081} && printf 'GET /actuator/health/liveness HTTP/1.0\\r\\nHost: localhost\\r\\n\\r\\n' >&3 && grep -q '\"status\":\"UP\"' <&3"]

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
