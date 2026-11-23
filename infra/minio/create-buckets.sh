#!/usr/bin/env sh
# Internal one-shot helper for the Compose minio-init service, reached through `make infra-up*`.
set -eu
mc alias set local http://minio:9000 "$MINIO_ROOT_USER" "$MINIO_ROOT_PASSWORD"
mc mb --ignore-existing local/portal-documents
mc mb --ignore-existing local/portal-exports
mc anonymous set none local/portal-documents
mc anonymous set none local/portal-exports
