FROM gcr.io/distroless/cc-debian12:nonroot@sha256:9dac0a79194e45a7da0158a9c6da57b217585af0786db3845d1f0ec1a0dd182f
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
