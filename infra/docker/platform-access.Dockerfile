# shortcut: distroless digests are placeholders; replace with live sha256 from
#   docker buildx imagetools inspect gcr.io/distroless/java-base-debian12:nonroot
ARG JAVA_BASE_DISTROLESS=gcr.io/distroless/java-base-debian12:nonroot@sha256:a8e5290c5b66c0c4b04b2399e2cbeb0b8e3f83e8d45e70d7ac3c1bfbf5a6f3a2

# ── Stage 1: build ────────────────────────────────────────────────────────────
FROM eclipse-temurin:25-jdk@sha256:ce2ef9d2d67a68de5e196d4de9d743327c44a10b57fe02ec39f572c652cacfd3 AS build
WORKDIR /workspace
COPY . .
RUN ./gradlew :services:platform-access-service:installDist --no-daemon \
 && cp -r /workspace/services/platform-access-service/build/install/platform-access-service/lib /app/lib

# ── Stage 2: jlink ────────────────────────────────────────────────────────────
FROM eclipse-temurin:25-jdk@sha256:ce2ef9d2d67a68de5e196d4de9d743327c44a10b57fe02ec39f572c652cacfd3 AS jlink
COPY --from=build /app/lib /app/lib
RUN JDEPS_MODS=$(jdeps --ignore-missing-deps --print-module-deps --multi-release 25 \
      /app/lib/*.jar 2>/dev/null | tr -d '[:space:]') && \
    ALL_MODS="${JDEPS_MODS},java.base,java.logging,java.management,java.naming,java.net.http,java.sql,java.xml,java.instrument,jdk.crypto.ec,jdk.unsupported" && \
    UNIQUE_MODS=$(echo "${ALL_MODS}" | tr ',' '\n' | sort -u | tr '\n' ',' | sed 's/,$//') && \
    jlink \
      --module-path "${JAVA_HOME}/jmods" \
      --add-modules "${UNIQUE_MODS}" \
      --strip-debug \
      --no-man-pages \
      --no-header-files \
      --compress=zip-6 \
      --output /opt/java

# ── Stage 3: main-class file ──────────────────────────────────────────────────
FROM eclipse-temurin:25-jdk@sha256:ce2ef9d2d67a68de5e196d4de9d743327c44a10b57fe02ec39f572c652cacfd3 AS main-class
RUN printf -- '-cp\n/app/lib/*\ncom.subhrodip.placementportal.access.Application\n' > /app/main-class

# ── Final stage: distroless ───────────────────────────────────────────────────
FROM ${JAVA_BASE_DISTROLESS}
COPY --chown=65532:65532 /opt/java /opt/java
COPY --chown=65532:65532 /app/lib  /app/lib
COPY --chown=65532:65532 --chmod=0444 /app/main-class /app/main-class
USER 65532:65532
ENV JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=/tmp
ENV PORT=8081
EXPOSE 8081
HEALTHCHECK --interval=10s --timeout=5s --retries=20 \
  CMD ["/opt/java/bin/java", "-cp", "/app/lib/*", "com.subhrodip.placementportal.health.Healthcheck"]
ENTRYPOINT ["/opt/java/bin/java", "@/app/main-class"]
