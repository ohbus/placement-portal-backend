FROM apache/kafka:4.4.0

USER root

RUN /sbin/apk add --no-cache python3

COPY tools/src/portal_tools/infra/kafka_init.py /opt/portal-infra/kafka_init.py
RUN chmod 0755 /opt/portal-infra/kafka_init.py

USER appuser
