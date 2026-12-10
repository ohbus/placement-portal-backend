ARG JAVA_BASE_DISTROLESS=gcr.io/distroless/java-base-debian12:nonroot@sha256:a9930cad62d02853d7f3dede7281c4b916cbf74493c2d8d38564121aad92bf6c

# ── Stage 1: build ────────────────────────────────────────────────────────────
FROM eclipse-temurin:25-jdk@sha256:ce2ef9d2d67a68de5e196d4de9d743327c44a10b57fe02ec39f572c652cacfd3 AS build
ARG SERVICE
# shortcut: pre-built on host; run ./gradlew installDist before docker build
COPY services /build/services
COPY infra/migration-runner/build/install/migration-runner/lib /app/migration-lib
RUN cp -r "/build/services/${SERVICE}/build/install/${SERVICE}/lib" /app/lib

# ── Stage 2: jlink ────────────────────────────────────────────────────────────
FROM eclipse-temurin:25-jdk@sha256:ce2ef9d2d67a68de5e196d4de9d743327c44a10b57fe02ec39f572c652cacfd3 AS jlink
COPY --from=build /app/lib /app/lib
COPY --from=build /app/migration-lib /app/migration-lib
RUN jlink \
      --module-path "${JAVA_HOME}/jmods" \
      --add-modules "java.base,java.instrument,java.logging,java.management,java.naming,java.sql,java.xml,jdk.crypto.ec,jdk.unsupported" \
      --strip-debug \
      --no-man-pages \
      --no-header-files \
      --compress=zip-6 \
      --output /opt/jlink-runtime

# ── Final stage: distroless ───────────────────────────────────────────────────
FROM ${JAVA_BASE_DISTROLESS}
COPY --from=jlink --chown=65532:65532 /opt/jlink-runtime /opt/java
COPY --from=build --chown=65532:65532 /app/lib /app/lib
COPY --from=build --chown=65532:65532 /app/migration-lib /app/migration-lib
USER 65532:65532
ENV JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/tmp
ENTRYPOINT ["/opt/java/bin/java", "-cp", "/app/migration-lib/*:/app/lib/*", "com.subhrodip.placementportal.migration.MigrationRunner"]
