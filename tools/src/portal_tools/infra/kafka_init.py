"""Create required Kafka topics idempotently for local Compose."""

from __future__ import annotations

import argparse
import subprocess
import sys
from collections.abc import Sequence

KAFKA_TOPICS_BIN = "/opt/kafka/bin/kafka-topics.sh"
BOOTSTRAP_SERVER = "kafka:9092"

TOPICS: tuple[str, ...] = (
    "topology.institution.v1",
    "topology.campus.v1",
    "topology.department.v1",
    "topology.relationship.v1",
    "identity.membership.v1",
    "identity.role.v1",
    "identity.permission.v1",
    "student.application.v1",
    "student.enrolled.v1",
    "academics.registration.v1",
    "attendance.marked.v1",
    "finance.payment.v1",
    "assessment.result.published.v1",
    "assessment.result.corrected.v1",
    "assessment.transcript.generated.v1",
    "document.scan.completed.v1",
    "communication.notice.delivered.v1",
    "audit.recorded.v1",
    "analytics.kpi.updated.v1",
    "platform.events.v1.dlq",
)


def create_topics(
    *,
    bootstrap_server: str = BOOTSTRAP_SERVER,
    kafka_topics_bin: str = KAFKA_TOPICS_BIN,
    topics: Sequence[str] = TOPICS,
) -> None:
    """Create every required Kafka topic if it does not already exist."""
    for topic in topics:
        subprocess.run(
            [
                kafka_topics_bin,
                "--bootstrap-server",
                bootstrap_server,
                "--create",
                "--if-not-exists",
                "--topic",
                topic,
                "--partitions",
                "3",
                "--replication-factor",
                "1",
            ],
            check=True,
        )


def main(argv: Sequence[str] | None = None) -> int:
    """CLI entrypoint for Kafka topic initialization."""
    parser = argparse.ArgumentParser(description="Create required Kafka topics.")
    parser.parse_args(argv)

    try:
        create_topics()
    except (OSError, subprocess.CalledProcessError) as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
