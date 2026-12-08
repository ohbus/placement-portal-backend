FROM bitnamilegacy/minio-client:2025.7.21-debian-12-r3

USER root

RUN apt-get update \
    && apt-get install -y --no-install-recommends python3 \
    && rm -rf /var/lib/apt/lists/*

COPY tools/src/portal_tools/infra/minio_init.py /opt/portal-infra/minio_init.py
RUN chmod 0755 /opt/portal-infra/minio_init.py

USER 1001
