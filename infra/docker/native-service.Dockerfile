FROM eclipse-temurin:25-jre@sha256:4ed132f6832e9804b123e89a849a7b4502756ae64a4ee08ebab939d9d5d0a9fa
ARG SERVICE
ARG PORT
ENV SERVICE=${SERVICE} PORT=${PORT}
WORKDIR /app
COPY "services/${SERVICE}/build/native/nativeCompile/${SERVICE}" "/app/bin/${SERVICE}"
RUN groupadd --system --gid 10001 app && useradd --system --uid 10001 --gid 10001 --home-dir /nonexistent --shell /usr/sbin/nologin app \
  && chmod 0555 "/app/bin/${SERVICE}" \
  && chown -R 10001:10001 /app
USER 10001:10001
EXPOSE ${PORT}
HEALTHCHECK --interval=5s --timeout=3s --retries=6 CMD-SHELL "kill -0 1"
ENTRYPOINT ["/bin/sh", "-c", "exec /app/bin/$SERVICE"]
