FROM eclipse-temurin:25-jdk@sha256:ce2ef9d2d67a68de5e196d4de9d743327c44a10b57fe02ec39f572c652cacfd3 AS build
ARG SERVICE
WORKDIR /workspace
COPY . .
RUN ./gradlew ":services:${SERVICE}:installDist" --no-daemon

FROM eclipse-temurin:25-jre@sha256:4ed132f6832e9804b123e89a849a7b4502756ae64a4ee08ebab939d9d5d0a9fa
ARG SERVICE
ARG PORT
ENV SERVICE=${SERVICE} PORT=${PORT}
ENV JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/tmp
WORKDIR /app
COPY --from=build "/workspace/services/${SERVICE}/build/install/${SERVICE}" /app
RUN groupadd --system --gid 10001 app && useradd --system --uid 10001 --gid 10001 --home-dir /nonexistent --shell /usr/sbin/nologin app \
  && chown -R 10001:10001 /app
USER 10001:10001
EXPOSE ${PORT}
HEALTHCHECK --interval=10s --timeout=5s --retries=20 CMD bash -c "exec 3<>/dev/tcp/127.0.0.1/${PORT}; printf 'GET /api/v1/health HTTP/1.0\\r\\n\\r\\n' >&3; grep -q ' 200 ' <&3"
ENTRYPOINT ["/bin/sh", "-c", "exec /app/bin/$SERVICE"]
