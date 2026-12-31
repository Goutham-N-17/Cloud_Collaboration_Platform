FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml ./
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -ntp dependency:go-offline || true
COPY src/main src/main
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -ntp -DskipTests package \
    && java -Djarmode=tools -jar target/collab-backend.jar extract --layers --launcher --destination /layers

FROM eclipse-temurin:21-jre-noble
# Security updates that are newer than the base image.
RUN apt-get update && apt-get upgrade -y && rm -rf /var/lib/apt/lists/*
RUN groupadd --system --gid 10001 collab && useradd --system --uid 10001 --gid collab --no-create-home --shell /usr/sbin/nologin collab
WORKDIR /app
COPY --from=build /layers/dependencies/ ./
COPY --from=build /layers/spring-boot-loader/ ./
COPY --from=build /layers/snapshot-dependencies/ ./
COPY --from=build /layers/application/ ./
# The image has no curl; bash can speak enough HTTP for a health check.
COPY --chmod=0755 <<'EOF' /usr/local/bin/healthcheck
#!/bin/bash
exec 3<>/dev/tcp/127.0.0.1/8081 || exit 1
printf 'GET /actuator/health/%s HTTP/1.0\r\nHost: localhost\r\n\r\n' "${1:-readiness}" >&3
head -n 1 <&3 | grep -q ' 200'
EOF
USER 10001:10001
EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError -Djava.awt.headless=true"
HEALTHCHECK --interval=5s --timeout=3s --start-period=60s --retries=12 CMD ["healthcheck"]
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
