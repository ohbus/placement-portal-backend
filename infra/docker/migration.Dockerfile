FROM eclipse-temurin:25-jdk@sha256:ce2ef9d2d67a68de5e196d4de9d743327c44a10b57fe02ec39f572c652cacfd3 AS build
ARG SERVICE
WORKDIR /workspace
COPY . .
RUN ./gradlew ":services:${SERVICE}:installDist" --no-daemon
COPY infra/docker/MigrationRunner.java /tmp/MigrationRunner.java
RUN javac -cp "/workspace/services/${SERVICE}/build/install/${SERVICE}/lib/*" -d /tmp /tmp/MigrationRunner.java \
  && jar --create --file /tmp/migration-runner.jar -C /tmp MigrationRunner.class

FROM eclipse-temurin:25-jre@sha256:4ed132f6832e9804b123e89a849a7b4502756ae64a4ee08ebab939d9d5d0a9fa
ARG SERVICE
ENV JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/tmp
WORKDIR /app
COPY --from=build /workspace/services/${SERVICE}/build/install/${SERVICE}/lib /app/lib
COPY --from=build /tmp/migration-runner.jar /app/migration-runner.jar
RUN groupadd --system --gid 10001 app && useradd --system --uid 10001 --gid 10001 --home-dir /nonexistent --shell /usr/sbin/nologin app \
  && chown -R 10001:10001 /app
USER 10001:10001
ENTRYPOINT ["java", "-cp", "/app/migration-runner.jar:/app/lib/*", "MigrationRunner"]
