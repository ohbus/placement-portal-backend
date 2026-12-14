FROM postgres:19.0

RUN apt-get update \
    && apt-get install -y --no-install-recommends python3 \
    && rm -rf /var/lib/apt/lists/*

COPY tools/src/portal_tools/infra/postgres_init.py /opt/portal-infra/postgres_init.py
RUN chmod 0755 /opt/portal-infra/postgres_init.py
