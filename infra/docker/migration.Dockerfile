# shortcut: distroless digests are placeholders; replace with live sha256 from
#   docker buildx imagetools inspect gcr.io/distroless/java-base-debian12:nonroot
ARG JAVA_BASE_DISTROLESS=gcr.io/distroless/java-base-debian12:nonroot@sha256:a8e5290c5b66c0c4b04b2399e2cbeb0b8e3f83e8d45e70d7ac3c1bfbf5a6f3a2

# ── Stage 1: build ────────────────────────────────────────────────────────────
FROM eclipse-temurin:25-jdk@sha256:ce2ef9d2d67a68de5e196d4de9d743327c44a10b57fe02ec39f572c652cacfd3 AS build
ARG SERVICE
WORKDIR /workspace
COPY . .
RUN ./gradlew ":services:${SERVICE}:installDist" ":infra:migration-runner:installDist" --no-daemon \
 && cp -r "/workspace/services/${SERVICE}/build/install/${SERVICE}/lib" /app/lib \
 && cp -r /workspace/infra/migration-runner/build/install/migration-runner/lib /app/migration-lib

# ── Stage 2: jlink ────────────────────────────────────────────────────────────
FROM eclipse-temurin:25-jdk@sha256:ce2ef9d2d67a68de5e196d4de9d743327c44a10b57fe02ec39f572c652cacfd3 AS jlink
COPY --from=build /app/lib /app/lib
COPY --from=build /app/migration-lib /app/migration-lib
RUN JDEPS_MODS=$(jdeps --ignore-missing-deps --print-module-deps --multi-release 25 \
      /app/lib/*.jar /app/migration-lib/*.jar 2>/dev/null | tr -d '[:space:]') && \
    ALL_MODS="${JDEPS_MODS},java.base,java.logging,java.management,java.naming,java.sql,java.xml,jdk.crypto.ec" && \
    UNIQUE_MODS=$(echo "${ALL_MODS}" | tr ',' '\n' | sort -u | tr '\n' ',' | sed 's/,$//') && \
    jlink \
      --module-path "${JAVA_HOME}/jmods" \
      --add-modules "${UNIQUE_MODS}" \
      --strip-debug \
      --no-man-pages \
      --no-header-files \
      --compress=zip-6 \
      --output /opt/java

# ── Final stage: distroless ───────────────────────────────────────────────────
FROM ${JAVA_BASE_DISTROLESS}
COPY --chown=65532:65532 /opt/java       /opt/java
COPY --chown=65532:65532 /app/lib        /app/lib
COPY --chown=65532:65532 /app/migration-lib /app/migration-lib
USER 65532:65532
ENV JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/tmp
ENTRYPOINT ["/opt/java/bin/java", "-cp", "/app/migration-lib/*:/app/lib/*", "com.subhrodip.placementportal.migration.MigrationRunner"]
