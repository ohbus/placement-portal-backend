# shortcut: distroless digests are placeholders; replace with live sha256 from
#   docker buildx imagetools inspect gcr.io/distroless/cc-debian12:nonroot
FROM gcr.io/distroless/cc-debian12:nonroot@sha256:c1b4f9d3e7c8a2b5f6e4d8c9a1b3f7e5d2c4a6b8e1f3d5c7a9b2e4f6d8c0a1
ARG SERVICE
ARG PORT
ARG NATIVE_BINARY
ENV SERVICE=${SERVICE} PORT=${PORT}
WORKDIR /app
COPY --chown=65532:65532 --chmod=0555 "${NATIVE_BINARY}" /app/service
USER 65532:65532
EXPOSE ${PORT}
HEALTHCHECK --interval=5s --timeout=3s --retries=6 CMD ["/app/service", "--healthcheck"]
ENTRYPOINT ["/app/service"]
