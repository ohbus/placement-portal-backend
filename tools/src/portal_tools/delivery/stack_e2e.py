"""Authenticated Compose stack end-to-end verification."""

from __future__ import annotations

import argparse
import json
import os
import re
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from typing import Any

UUID_RE = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

INSTITUTION_ID = "00000000-0000-0000-0000-000000000001"
FACULTY_SUBJECT_ID = "00000000-0000-0000-0000-0000000000f1"
PRIVACY_CHALLENGE_ID = "00000000-0000-0000-0000-0000000000c1"

DOMAIN_PROBES: tuple[tuple[str, int, str, str], ...] = (
    (
        "admissions-student-service",
        8082,
        "GET",
        "/api/v1/applications/00000000-0000-0000-0000-000000000111",
    ),
    (
        "academics-attendance-service",
        8083,
        "GET",
        "/api/v1/academics/attendance/shortages/00000000-0000-0000-0000-000000000121",
    ),
    ("finance-service", 8084, "POST", "/api/v1/finance/demands"),
    (
        "assessment-result-service",
        8085,
        "GET",
        (
            "/api/v1/assessment/results/00000000-0000-0000-0000-000000000001/"
            "00000000-0000-0000-0000-000000000161"
        ),
    ),
    ("communication-service", 8086, "POST", "/api/v1/notices"),
    (
        "document-service",
        8087,
        "GET",
        "/api/v1/documents/00000000-0000-0000-0000-000000000181/download",
    ),
    (
        "analytics-service",
        8089,
        "GET",
        "/api/v1/analytics/kpis/enrolment-total/00000000-0000-0000-0000-000000000001",
    ),
)


class StackE2EError(RuntimeError):
    """Raised when a stack E2E verification stage fails."""


def require_uuid_values(*values: str) -> None:
    """Ensure every provided value is a canonical lowercase UUID."""
    for value in values:
        if not UUID_RE.match(value):
            raise StackE2EError("expected a canonical UUID for lifecycle evidence")


def _parse_json(body: bytes, *, parse_float: Any = None) -> Any:
    return json.loads(body.decode("utf-8"), parse_float=parse_float)


def _json_field(body: bytes, field_name: str) -> Any:
    return _parse_json(body)[field_name]


@dataclass
class StackE2ERunner:
    """Runs all authenticated Compose E2E stages against a running stack."""

    gateway_url: str
    keycloak_url: str
    compose_cmd: list[str]
    correlation_id: str
    traceparent: str
    run_id: str
    stage: str = "bootstrap"
    common_headers: dict[str, str] = field(default_factory=dict)

    def _run_cmd(
        self,
        cmd: list[str],
        *,
        stdin_text: str | None = None,
        check: bool = True,
    ) -> subprocess.CompletedProcess[str]:
        result = subprocess.run(
            cmd,
            input=stdin_text,
            capture_output=True,
            text=True,
            check=False,
        )
        if check and result.returncode != 0:
            raise StackE2EError(
                f"command failed ({result.returncode}): {' '.join(cmd)}\n{result.stderr.strip()}"
            )
        return result

    def _compose(self, *args: str, stdin_text: str | None = None, check: bool = True) -> str:
        return self._run_cmd(
            [*self.compose_cmd, *args],
            stdin_text=stdin_text,
            check=check,
        ).stdout

    def _request_status(
        self,
        url: str,
        *,
        method: str = "GET",
        headers: dict[str, str] | None = None,
        data: bytes | None = None,
        noproxy: bool = False,
        attempts: int = 3,
    ) -> tuple[int, bytes]:
        opener = (
            urllib.request.build_opener(urllib.request.ProxyHandler({}))
            if noproxy
            else urllib.request.build_opener()
        )
        for attempt in range(1, attempts + 1):
            req = urllib.request.Request(url, data=data, headers=headers or {}, method=method)
            try:
                with opener.open(req, timeout=15.0) as resp:
                    return int(resp.status), resp.read()
            except urllib.error.HTTPError as exc:
                return int(exc.code), exc.read()
            except (urllib.error.URLError, TimeoutError, OSError):
                if attempt < attempts:
                    time.sleep(1)
        return 0, b""

    def _require_status(self, expected: int, actual: int, body: bytes) -> None:
        if actual != expected:
            preview = body.decode("utf-8", errors="replace").splitlines()[:80]
            raise StackE2EError(
                f"expected HTTP {expected}, received HTTP {actual}\n" + "\n".join(preview)
            )

    def _domain_request(
        self,
        expected: int,
        port: int,
        method: str,
        path: str,
        idempotency_key: str,
        payload: dict[str, Any] | None = None,
    ) -> bytes:
        headers = {
            **self.common_headers,
            "X-Institution-Id": INSTITUTION_ID,
            "X-Access-Reason": "compose synthetic lifecycle journey",
            "Idempotency-Key": idempotency_key,
        }
        body_bytes: bytes | None = None
        if payload is not None:
            headers["Content-Type"] = "application/json"
            body_bytes = json.dumps(payload).encode("utf-8")
        self.stage = f"HTTP {method} {path}"
        status, body = self._request_status(
            f"http://127.0.0.1:{port}{path}",
            method=method,
            headers=headers,
            data=body_bytes,
            noproxy=True,
        )
        self._require_status(expected, status, body)
        return body

    def _db_query(self, sql: str, database: str = "platform_access") -> str:
        self.stage = f"database query ({database})"
        wrapped = (
            f"set statement_timeout = '5s';\nset default_transaction_read_only = on;\n{sql}\n"
        )
        psql_cmd = (
            'PGCONNECT_TIMEOUT=5 PGPASSWORD="${POSTGRES_PASSWORD:-example-only-change-me}" '
            'psql -XqAt -v ON_ERROR_STOP=1 -h 127.0.0.1 -U "${POSTGRES_USER:-placement}" -d "$1"'
        )
        return self._compose(
            "exec",
            "-T",
            "postgres",
            "sh",
            "-c",
            psql_cmd,
            "sh",
            database,
            stdin_text=wrapped,
        ).strip()

    def _require_database_checks(self, database: str, sql: str) -> None:
        failures = self._db_query(sql, database)
        if failures:
            raise StackE2EError(f"lifecycle database checks failed in {database}:\n{failures}")

    def _fetch_token(self, username: str) -> str:
        form = urllib.parse.urlencode(
            {
                "grant_type": "password",
                "client_id": "placement-portal-api",
                "username": username,
                "password": "example-only-change-me",
            }
        ).encode("utf-8")
        status, body = self._request_status(
            f"{self.keycloak_url}/realms/placement-portal-local/protocol/openid-connect/token",
            method="POST",
            headers={"Content-Type": "application/x-www-form-urlencoded"},
            data=form,
        )
        self._require_status(200, status, body)
        return str(_json_field(body, "access_token"))

    def assert_compose_managed_apps(self) -> None:
        self.stage = "assert_compose_managed_apps"
        services = ["gateway-service", "platform-access-service", *(p[0] for p in DOMAIN_PROBES)]
        project = json.loads(self._compose("config", "--format", "json"))["name"]
        rows_raw = self._compose(
            "--profile",
            "app",
            "ps",
            "--all",
            "--format",
            "{{.Service}}|{{.State}}|{{.Health}}|{{.ExitCode}}|{{.Name}}",
        )
        rows: dict[str, tuple[str, str, str, str]] = {}
        for line in rows_raw.splitlines():
            parts = line.split("|", 4)
            if len(parts) == 5 and parts[0] not in rows:
                rows[parts[0]] = (parts[1], parts[2], parts[3], parts[4])

        for service in services:
            if service not in rows:
                raise StackE2EError(f"missing Compose-managed app service: {service}")
            state, health, exit_code, container = rows[service]
            if not (state == "running" and health == "healthy" and exit_code == "0"):
                raise StackE2EError(
                    f"app service is not healthy under Compose: {service} "
                    f"({service}|{state}|{health}|{exit_code}|{container})"
                )
            labels = self._run_cmd(
                [
                    "docker",
                    "inspect",
                    "--format",
                    (
                        '{{index .Config.Labels "com.docker.compose.project"}}|'
                        '{{index .Config.Labels "com.docker.compose.service"}}'
                    ),
                    container,
                ]
            ).stdout.strip()
            if labels != f"{project}|{service}":
                raise StackE2EError(f"app container is not Compose-managed: {container}")

    def assert_domain_authentication_boundaries(self) -> None:
        self.stage = "assert_domain_authentication_boundaries"
        for service, port, method, path in DOMAIN_PROBES:
            published_port = self._compose("--profile", "app", "port", service, str(port)).strip()
            if published_port not in {f"0.0.0.0:{port}", f"127.0.0.1:{port}"}:
                raise StackE2EError(
                    f"expected {service} on local TCP port {port}, found {published_port}"
                )
            headers = {
                "X-Institution-Id": INSTITUTION_ID,
                "X-Access-Reason": "synthetic authentication boundary",
            }
            data: bytes | None = None
            if method == "POST":
                headers["Idempotency-Key"] = "synthetic-authentication-boundary"
                headers["Content-Type"] = "application/json"
                data = b"{}"
            status, _ = self._request_status(
                f"http://127.0.0.1:{port}{path}",
                method=method,
                headers=headers,
                data=data,
                noproxy=True,
            )
            if status != 401:
                raise StackE2EError(
                    f"expected HTTP 401 for unauthenticated {service} {method} {path}, "
                    f"received HTTP {status}"
                )
        print("domain authentication boundaries passed")

    def assert_mailpit_notice_delivery(self) -> None:
        self.stage = "assert_mailpit_notice_delivery"
        key = f"compose-notice-{self.run_id}"
        recipient = f"compose-{self.run_id}@example.invalid"
        payload = {
            "institutionId": INSTITUTION_ID,
            "templateName": "compose-smoke",
            "templateVersion": 1,
            "audience": "synthetic",
            "subject": f"Compose notice {self.run_id}",
            "body": "Synthetic Mailpit delivery",
            "recipients": [
                {
                    "subjectReference": f"student-{self.run_id}",
                    "channel": "EMAIL",
                    "destination": recipient,
                }
            ],
        }
        status, body = self._request_status(
            "http://127.0.0.1:8086/api/v1/notices",
            method="POST",
            headers={
                **self.common_headers,
                "X-Institution-Id": INSTITUTION_ID,
                "X-Access-Reason": "compose synthetic notice delivery",
                "X-MFA-Assurance": "MFA_RECENT",
                "Idempotency-Key": key,
                "Content-Type": "application/json",
            },
            data=json.dumps(payload).encode("utf-8"),
            noproxy=True,
        )
        self._require_status(201, status, body)
        mp_status, mp_body = self._request_status(
            "http://127.0.0.1:8025/api/v1/messages", noproxy=True
        )
        self._require_status(200, mp_status, mp_body)
        message_count = int(_json_field(mp_body, "messages_count"))
        if message_count < 1:
            raise StackE2EError("Mailpit did not receive the synthetic notice")
        print(
            f"authenticated communication delivery passed: recipient={recipient} "
            f"messages={message_count}"
        )

    def assert_admin_control_plane(self) -> None:
        self.stage = "assert_admin_control_plane"
        base = "http://127.0.0.1:8090/api/v1/admin"

        status, body = self._request_status(
            f"{base}/control-plane/scope?institutionId={INSTITUTION_ID}",
            headers={**self.common_headers, "X-Access-Reason": "compose admin scope read"},
            noproxy=True,
        )
        self._require_status(200, status, body)
        if _json_field(body, "scope") != INSTITUTION_ID:
            raise StackE2EError(
                "provider admin did not receive the requested institution control-plane scope"
            )

        for endpoint in ("health", "idp", "kafka", "kpis", "dashboards"):
            status, body = self._request_status(
                f"{base}/control-plane/{endpoint}",
                headers={
                    **self.common_headers,
                    "X-Access-Reason": "compose admin control-plane read",
                },
                noproxy=True,
            )
            self._require_status(200, status, body)

        status, body = self._request_status(
            f"{base}/audit?from=2025-01-01T00:00:00Z&to=2025-01-01T00:01:00Z"
            "&limit=10&scope=GLOBAL_PROVIDER",
            headers={**self.common_headers, "X-Access-Reason": "compose admin audit read"},
            noproxy=True,
        )
        if status not in (200, 503):
            raise StackE2EError(f"unexpected admin audit status: {status}")

        replay_key = f"compose-admin-replay-{self.run_id}"
        replay_body = json.dumps(
            {
                "scope": "INSTITUTION",
                "institutionId": INSTITUTION_ID,
                "dlqRecordId": "00000000-0000-0000-0000-000000000991",
            }
        ).encode("utf-8")
        replay_headers = {
            **self.common_headers,
            "X-Access-Reason": "compose admin replay",
            "X-MFA-Assurance": "MFA_RECENT",
            "Idempotency-Key": replay_key,
            "Content-Type": "application/json",
        }
        status, body = self._request_status(
            f"{base}/reliability/replay",
            method="POST",
            headers=replay_headers,
            data=replay_body,
            noproxy=True,
        )
        self._require_status(202, status, body)
        replay_command_id = _json_field(body, "commandId")

        dup_status, dup_body = self._request_status(
            f"{base}/reliability/replay",
            method="POST",
            headers=replay_headers,
            data=replay_body,
            noproxy=True,
        )
        self._require_status(202, dup_status, dup_body)
        if _json_field(dup_body, "commandId") != replay_command_id:
            raise StackE2EError("admin replay idempotency returned a different command")
        print(f"admin control-plane E2E passed: replay={replay_command_id}")

    def assert_privacy_http_flow(self) -> None:
        self.stage = "assert_privacy_http_flow"
        base = "http://127.0.0.1:8088/api/v1"
        policy_record = {
            "policyId": f"compose-policy-{self.run_id}",
            "purpose": "privacy",
            "noticeVersion": "v1",
            "retentionClass": "short",
            "legalBases": ["consent"],
            "consentRequired": False,
            "active": True,
        }
        status, body = self._request_status(
            f"{base}/admin/privacy/policies",
            method="POST",
            headers={
                **self.common_headers,
                "X-Access-Reason": "compose privacy policy",
                "Idempotency-Key": f"compose-privacy-policy-{self.run_id}",
                "Content-Type": "application/json",
            },
            data=json.dumps({"institutionId": INSTITUTION_ID, "record": policy_record}).encode(
                "utf-8"
            ),
            noproxy=True,
        )
        self._require_status(201, status, body)

        subject_token = self._fetch_token("privacy-subject")
        subject_headers = {
            "Authorization": f"Bearer {subject_token}",
            "X-Correlation-Id": self.correlation_id,
            "traceparent": self.traceparent,
        }

        status, body = self._request_status(
            f"{base}/privacy/verifications",
            method="POST",
            headers={
                **subject_headers,
                "Idempotency-Key": f"compose-privacy-verification-{self.run_id}",
                "Content-Type": "application/json",
            },
            data=json.dumps(
                {"institutionId": INSTITUTION_ID, "challengeId": PRIVACY_CHALLENGE_ID}
            ).encode("utf-8"),
            noproxy=True,
        )
        self._require_status(201, status, body)
        verification_id = str(_json_field(body, "verificationId"))
        require_uuid_values(verification_id)

        req_headers = {
            **subject_headers,
            "Idempotency-Key": f"compose-privacy-request-{self.run_id}",
            "Content-Type": "application/json",
        }
        req_payload = json.dumps(
            {"institutionId": INSTITUTION_ID, "verificationId": verification_id}
        ).encode("utf-8")
        status, body = self._request_status(
            f"{base}/privacy/requests/access",
            method="POST",
            headers=req_headers,
            data=req_payload,
            noproxy=True,
        )
        self._require_status(201, status, body)
        request_id = str(_json_field(body, "requestId"))
        require_uuid_values(request_id)

        dup_status, dup_body = self._request_status(
            f"{base}/privacy/requests/access",
            method="POST",
            headers=req_headers,
            data=req_payload,
            noproxy=True,
        )
        self._require_status(201, dup_status, dup_body)
        if str(_json_field(dup_body, "requestId")) != request_id:
            raise StackE2EError("privacy request retry returned a different request")

        status, body = self._request_status(
            f"{base}/admin/privacy/requests/{request_id}/approve",
            method="POST",
            headers={
                **self.common_headers,
                "X-Access-Reason": "compose privacy approval",
                "Idempotency-Key": f"compose-privacy-approval-{self.run_id}",
                "Content-Type": "application/json",
            },
            data=json.dumps({"institutionId": INSTITUTION_ID}).encode("utf-8"),
            noproxy=True,
        )
        self._require_status(200, status, body)
        if _json_field(body, "status") != "APPROVED":
            raise StackE2EError("privacy approval did not complete")

        export_headers = {
            **self.common_headers,
            "X-Access-Reason": "compose privacy export",
            "Idempotency-Key": f"compose-privacy-export-{self.run_id}",
            "Content-Type": "application/json",
        }
        export_payload = json.dumps(
            {"institutionId": INSTITUTION_ID, "format": "JSON"}
        ).encode("utf-8")
        status, body = self._request_status(
            f"{base}/admin/privacy/requests/{request_id}/export",
            method="POST",
            headers=export_headers,
            data=export_payload,
            noproxy=True,
        )
        self._require_status(201, status, body)
        artifact_id = str(_json_field(body, "artifactId"))
        capability = str(_json_field(body, "downloadCapability"))
        require_uuid_values(artifact_id)

        dup_status, dup_body = self._request_status(
            f"{base}/admin/privacy/requests/{request_id}/export",
            method="POST",
            headers=export_headers,
            data=export_payload,
            noproxy=True,
        )
        self._require_status(201, dup_status, dup_body)
        if str(_json_field(dup_body, "artifactId")) != artifact_id:
            raise StackE2EError("privacy export retry returned a different artifact")

        status, body = self._request_status(
            f"{base}/privacy/requests/{request_id}/artifacts/{artifact_id}",
            headers={**subject_headers, "X-Download-Capability": capability},
            noproxy=True,
        )
        self._require_status(200, status, body)
        if len(body) < 100:
            raise StackE2EError(f"privacy export download was unexpectedly small: {len(body)} bytes")
        print(
            f"privacy HTTP E2E passed: request={request_id} artifact={artifact_id} "
            f"bytes={len(body)}"
        )

    def _assert_lifecycle_kpi(
        self,
        event_type: str,
        kpi: str,
        database: str,
        source_table: str,
        aggregate_id: str,
        *,
        automatic: bool = False,
    ) -> None:
        path = f"/api/v1/analytics/kpis/{kpi}/{INSTITUTION_ID}"
        event_raw = self._db_query(
            "select jsonb_build_object('eventId', event_id, 'type', payload->'type', "
            "'institutionId', payload->'institutionId', 'occurredAt', payload->'time', "
            "'correlationId', payload->'correlationId', 'data', '{}'::jsonb) "
            f"from {source_table} where payload->>'aggregateId' = '{aggregate_id}' "
            f"and payload->>'type' = '{event_type}' "
            f"and payload->>'institutionId' = '{INSTITUTION_ID}' "
            f"and payload->>'correlationId' = '{self.correlation_id}'",
            database,
        )
        event_payload = json.loads(event_raw)
        event_id = str(event_payload["eventId"])
        require_uuid_values(event_id)

        before_bytes = self._domain_request(200, 8089, "GET", path, f"journey-kpi-before-{kpi}-{self.run_id}")
        if automatic:
            for _ in range(15):
                if _json_field(before_bytes, "lastEventId") == event_id:
                    break
                time.sleep(1)
                before_bytes = self._domain_request(
                    200, 8089, "GET", path, f"journey-kpi-before-{kpi}-{self.run_id}"
                )

        accepted_bytes = self._domain_request(
            202,
            8089,
            "POST",
            "/api/v1/analytics/events",
            f"journey-kpi-ingress-{kpi}-{self.run_id}",
            event_payload,
        )
        after_bytes = self._domain_request(
            200, 8089, "GET", path, f"journey-kpi-after-{kpi}-{self.run_id}"
        )

        before = _parse_json(before_bytes, parse_float=Decimal)
        accepted = _parse_json(accepted_bytes, parse_float=Decimal)
        after = _parse_json(after_bytes, parse_float=Decimal)

        if any(s["institutionId"] != INSTITUTION_ID or s["kpiId"] != kpi for s in (before, after)):
            raise StackE2EError(f"unexpected lifecycle KPI scope for {kpi}")
        allowed_outcomes = {"APPLIED"} if not automatic else {"APPLIED", "DUPLICATE"}
        applied_response = accepted["applied"] is True and accepted["outcome"] == "APPLIED"
        duplicate_response = accepted["applied"] is False and accepted["outcome"] == "DUPLICATE"
        if (not applied_response and not duplicate_response) or accepted["outcome"] not in allowed_outcomes:
            raise StackE2EError(f"lifecycle event was not applied to {kpi}")
        if applied_response and accepted.get("kpiId") != kpi:
            raise StackE2EError(f"lifecycle event was applied to the wrong KPI: {kpi}")
        if (
            after["value"] < before["value"]
            or after["value"] > before["value"] + 1
            or after["freshness"] != "FRESH"
            or after["lastEventId"] != event_id
        ):
            raise StackE2EError(f"lifecycle KPI {kpi} did not increase by one with a fresh source event")
        if not automatic and after["value"] != before["value"] + 1:
            raise StackE2EError(f"lifecycle KPI {kpi} did not increase by one through HTTP ingress")
        if automatic and applied_response and after["value"] != before["value"] + 1:
            raise StackE2EError(f"lifecycle KPI {kpi} applied without increasing exactly once")

        self._require_database_checks(
            "analytics",
            f"select '{kpi} event correlation' where not exists ("
            f"select 1 from analytics_events where event_id = '{event_id}' "
            f"and institution_id = '{INSTITUTION_ID}' and event_type = '{event_type}' "
            f"and correlation_id = '{self.correlation_id}' and processed);",
        )

    def assert_full_domain_journey(self) -> None:
        self.stage = "full-domain-journey"
        reason = "compose synthetic lifecycle journey"
        today_date = datetime.now(UTC).date()
        today = today_date.isoformat()
        starts = (today_date - timedelta(days=1)).isoformat()
        ends = (today_date + timedelta(days=30)).isoformat()

        year_id = str(
            _json_field(
                self._domain_request(
                    201,
                    8083,
                    "POST",
                    "/api/v1/academics/years",
                    f"journey-year-{self.run_id}",
                    {
                        "institutionId": INSTITUTION_ID,
                        "name": f"Journey Year {self.run_id}",
                        "startsOn": starts,
                        "endsOn": ends,
                    },
                ),
                "id",
            )
        )
        term_id = str(
            _json_field(
                self._domain_request(
                    201,
                    8083,
                    "POST",
                    "/api/v1/academics/terms",
                    f"journey-term-{self.run_id}",
                    {
                        "institutionId": INSTITUTION_ID,
                        "yearId": year_id,
                        "name": f"Journey Term {self.run_id}",
                        "startsOn": starts,
                        "endsOn": ends,
                    },
                ),
                "id",
            )
        )
        programme_id = str(
            _json_field(
                self._domain_request(
                    201,
                    8083,
                    "POST",
                    "/api/v1/academics/programmes",
                    f"journey-programme-{self.run_id}",
                    {
                        "institutionId": INSTITUTION_ID,
                        "code": f"JNY-{self.run_id}",
                        "name": "Synthetic Journey",
                    },
                ),
                "id",
            )
        )
        curriculum_id = str(
            _json_field(
                self._domain_request(
                    201,
                    8083,
                    "POST",
                    "/api/v1/academics/curricula",
                    f"journey-curriculum-{self.run_id}",
                    {
                        "institutionId": INSTITUTION_ID,
                        "programmeId": programme_id,
                        "version": "1",
                        "active": True,
                    },
                ),
                "id",
            )
        )
        course_id = str(
            _json_field(
                self._domain_request(
                    201,
                    8083,
                    "POST",
                    "/api/v1/academics/courses",
                    f"journey-course-{self.run_id}",
                    {
                        "institutionId": INSTITUTION_ID,
                        "code": f"JNY101-{self.run_id}",
                        "name": "Synthetic Course",
                        "credits": 3,
                        "prerequisites": [],
                    },
                ),
                "id",
            )
        )
        offering_id = str(
            _json_field(
                self._domain_request(
                    201,
                    8083,
                    "POST",
                    "/api/v1/academics/offerings",
                    f"journey-offering-{self.run_id}",
                    {
                        "institutionId": INSTITUTION_ID,
                        "termId": term_id,
                        "courseId": course_id,
                        "curriculumId": curriculum_id,
                        "section": "A",
                        "capacity": 30,
                        "facultySubject": FACULTY_SUBJECT_ID,
                    },
                ),
                "id",
            )
        )

        cycle_id = str(
            _json_field(
                self._domain_request(
                    201,
                    8082,
                    "POST",
                    "/api/v1/admissions/cycles",
                    f"journey-cycle-{self.run_id}",
                    {
                        "institutionId": INSTITUTION_ID,
                        "name": f"Synthetic Cycle {self.run_id}",
                        "opensAt": f"{starts}T00:00:00Z",
                        "closesAt": f"{ends}T23:59:59Z",
                    },
                ),
                "cycleId",
            )
        )
        app_body = self._domain_request(
            201,
            8082,
            "POST",
            "/api/v1/applications",
            f"journey-application-{self.run_id}",
            {
                "institutionId": INSTITUTION_ID,
                "cycleId": cycle_id,
                "programmeId": programme_id,
                "applicantReference": f"synthetic-{self.run_id}",
                "documentIds": [],
            },
        )
        application_id = str(_json_field(app_body, "applicationId"))
        if _json_field(app_body, "state") != "SUBMITTED":
            raise StackE2EError("created application is not in SUBMITTED state")
        for transition in ("START_REVIEW", "VERIFY", "OFFER", "ACCEPT"):
            self._domain_request(
                200,
                8082,
                "POST",
                f"/api/v1/applications/{application_id}/transitions",
                f"journey-transition-{transition}-{self.run_id}",
                {
                    "institutionId": INSTITUTION_ID,
                    "action": transition,
                    "requestedItems": [],
                    "reason": reason,
                },
            )
        enrolment_payload = {
            "applicationId": application_id,
            "institutionId": INSTITUTION_ID,
            "operatingInstitutionId": INSTITUTION_ID,
            "awardingInstitutionId": INSTITUTION_ID,
        }
        student_id = str(
            _json_field(
                self._domain_request(
                    201, 8082, "POST", "/api/v1/enrolments", f"journey-enrolment-{self.run_id}", enrolment_payload
                ),
                "studentId",
            )
        )

        registration_id = str(
            _json_field(
                self._domain_request(
                    201,
                    8083,
                    "POST",
                    "/api/v1/academics/registrations",
                    f"journey-registration-{self.run_id}",
                    {"institutionId": INSTITUTION_ID, "studentId": student_id, "offeringId": offering_id},
                ),
                "id",
            )
        )
        session_id = str(
            _json_field(
                self._domain_request(
                    201,
                    8083,
                    "POST",
                    "/api/v1/academics/attendance/sessions",
                    f"journey-session-{self.run_id}",
                    {"institutionId": INSTITUTION_ID, "offeringId": offering_id, "sessionDate": today},
                ),
                "id",
            )
        )
        attendance_payload = {
            "institutionId": INSTITUTION_ID,
            "sessionId": session_id,
            "studentId": student_id,
            "status": "PRESENT",
        }
        attendance_id = str(
            _json_field(
                self._domain_request(
                    201,
                    8083,
                    "POST",
                    "/api/v1/academics/attendance/marks",
                    f"journey-attendance-{self.run_id}",
                    attendance_payload,
                ),
                "markId",
            )
        )

        self._domain_request(
            201,
            8084,
            "POST",
            "/api/v1/finance/fee-structures",
            f"journey-fee-{self.run_id}",
            {
                "institutionId": INSTITUTION_ID,
                "academicTermId": term_id,
                "name": "Synthetic Fee",
                "amount": "1000.00",
                "reason": reason,
            },
        )
        elig_body = self._domain_request(
            200,
            8084,
            "POST",
            "/api/v1/finance/eligibility",
            f"journey-eligibility-{self.run_id}",
            {
                "institutionId": INSTITUTION_ID,
                "academicTermId": term_id,
                "studentId": student_id,
                "eligible": True,
                "validUntil": ends,
                "reason": reason,
            },
        )
        if _json_field(elig_body, "status") != "APPLIED":
            raise StackE2EError("finance eligibility was not applied")

        demand_status = 0
        demand_body = b""
        demand_payload = json.dumps(
            {
                "institutionId": INSTITUTION_ID,
                "studentId": student_id,
                "academicTermId": term_id,
                "amount": "1000.00",
                "concession": "0.00",
                "dueDate": ends,
                "reason": reason,
            }
        ).encode("utf-8")
        for _ in range(15):
            demand_status, demand_body = self._request_status(
                "http://127.0.0.1:8084/api/v1/finance/demands",
                method="POST",
                headers={
                    **self.common_headers,
                    "X-Access-Reason": reason,
                    "Idempotency-Key": f"journey-demand-{self.run_id}",
                    "Content-Type": "application/json",
                },
                data=demand_payload,
                noproxy=True,
            )
            if demand_status == 201:
                break
            time.sleep(1)
        self._require_status(201, demand_status, demand_body)
        demand_id = str(_json_field(demand_body, "demandId"))

        pay_body = self._domain_request(
            200,
            8084,
            "POST",
            "/api/v1/finance/payments",
            f"journey-payment-{self.run_id}",
            {
                "institutionId": INSTITUTION_ID,
                "demandId": demand_id,
                "amount": "1000.00",
                "outcome": "SUCCESS",
                "providerReference": f"local-journey-{self.run_id}",
                "reason": reason,
            },
        )
        payment_id = str(_json_field(pay_body, "paymentId"))
        if _json_field(pay_body, "status") != "SUCCEEDED":
            raise StackE2EError("synthetic lifecycle payment did not succeed")

        scheme_id = str(
            _json_field(
                self._domain_request(
                    200,
                    8085,
                    "POST",
                    "/api/v1/assessment/schemes",
                    f"journey-scheme-{self.run_id}",
                    {
                        "institutionId": INSTITUTION_ID,
                        "name": "Synthetic Scheme",
                        "passMark": "40",
                        "maxMark": "100",
                        "reason": reason,
                    },
                ),
                "schemeId",
            )
        )
        examination_id = str(
            _json_field(
                self._domain_request(
                    200,
                    8085,
                    "POST",
                    "/api/v1/assessment/examinations",
                    f"journey-exam-{self.run_id}",
                    {
                        "institutionId": INSTITUTION_ID,
                        "schemeId": scheme_id,
                        "courseId": course_id,
                        "termId": term_id,
                        "startsAt": f"{today}T09:00:00Z",
                        "reason": reason,
                    },
                ),
                "examinationId",
            )
        )
        mark_id = str(
            _json_field(
                self._domain_request(
                    200,
                    8085,
                    "POST",
                    "/api/v1/assessment/marks",
                    f"journey-assessment-mark-{self.run_id}",
                    {
                        "institutionId": INSTITUTION_ID,
                        "examinationId": examination_id,
                        "studentId": student_id,
                        "mark": "85",
                        "reason": reason,
                        "componentMarks": {},
                    },
                ),
                "markId",
            )
        )
        for state in ("REVIEWED", "MODERATED", "APPROVED"):
            self._domain_request(
                200,
                8085,
                "POST",
                f"/api/v1/assessment/marks/{INSTITUTION_ID}/{examination_id}/{student_id}/{state}",
                f"journey-mark-{state}-{self.run_id}",
                {},
            )
        result_id = str(
            _json_field(
                self._domain_request(
                    200,
                    8085,
                    "POST",
                    f"/api/v1/assessment/results/{INSTITUTION_ID}/{examination_id}/{student_id}/publish",
                    f"journey-publish-{self.run_id}",
                    {},
                ),
                "resultId",
            )
        )
        transcript_id = str(
            _json_field(
                self._domain_request(
                    200,
                    8085,
                    "POST",
                    f"/api/v1/assessment/transcripts/{INSTITUTION_ID}/{student_id}",
                    f"journey-transcript-{self.run_id}",
                    {},
                ),
                "transcriptId",
            )
        )

        require_uuid_values(
            cycle_id,
            application_id,
            student_id,
            offering_id,
            registration_id,
            session_id,
            attendance_id,
            term_id,
            demand_id,
            payment_id,
            examination_id,
            mark_id,
            result_id,
            transcript_id,
        )

        self._require_database_checks(
            "admissions_student",
            f"""
select name from (values
  ('accepted application', (select count(*) = 1 and bool_and(application_id = '{application_id}' and state = 'ACCEPTED')
    from applications where institution_id = '{INSTITUTION_ID}' and cycle_id = '{cycle_id}')),
  ('student', (select count(*) = 1 and bool_and(student_id = '{student_id}')
    from students where institution_id = '{INSTITUTION_ID}' and source_application_id = '{application_id}')),
  ('enrolment', (select count(*) = 1 and bool_and(student_id = '{student_id}' and status = 'ENROLLED')
    from enrolments where institution_id = '{INSTITUTION_ID}' and application_id = '{application_id}')),
  ('correlated enrolment audit', (select count(*) = 1 and bool_and(correlation_id = '{self.correlation_id}' and outcome = 'SUCCESS')
    from audit_records where institution_id = '{INSTITUTION_ID}' and action = 'admissions.enrol' and target_id = '{student_id}')),
  ('enrolment event context', (select count(*) = 1 and bool_and(correlation_id = '{self.correlation_id}' and traceparent = '{self.traceparent}')
    from outbox_events where topic = 'student.enrolled.v1' and event_key = '{student_id}'))
) as checks(name, passed) where passed is not true;
""",
        )

        self._require_database_checks(
            "academics_attendance",
            f"""
select name from (values
  ('active registration', (select count(*) = 1 and bool_and(registration_id = '{registration_id}' and state = 'ACTIVE')
    from registrations where institution_id = '{INSTITUTION_ID}' and offering_id = '{offering_id}' and student_id = '{student_id}')),
  ('attendance mark', (select count(*) = 1 and bool_and(mark_id = '{attendance_id}' and status = 'PRESENT' and version = 1)
    from attendance_marks where institution_id = '{INSTITUTION_ID}' and session_id = '{session_id}' and student_id = '{student_id}')),
  ('correlated registration audit', (select count(*) = 1 and bool_and(correlation_id = '{self.correlation_id}' and outcome = 'SUCCESS')
    from academic_audit where institution_id = '{INSTITUTION_ID}' and operation = 'academic.registration.create' and target_id = '{registration_id}')),
  ('correlated attendance audit', (select count(*) = 1 and bool_and(correlation_id = '{self.correlation_id}' and outcome = 'SUCCESS')
    from academic_audit where institution_id = '{INSTITUTION_ID}' and operation = 'attendance.mark' and target_id = '{attendance_id}'))
) as checks(name, passed) where passed is not true;
""",
        )

        self._require_database_checks(
            "finance",
            f"""
select name from (values
  ('settled fee demand', (select count(*) = 1 and bool_and(demand_id = '{demand_id}' and status = 'PAID' and outstanding = 0)
    from demands where institution_id = '{INSTITUTION_ID}' and academic_term_id = '{term_id}' and student_id = '{student_id}')),
  ('succeeded local payment', (select count(*) = 1 and bool_and(payment_id = '{payment_id}' and status = 'SUCCEEDED' and amount = 1000)
    from payments where institution_id = '{INSTITUTION_ID}' and demand_id = '{demand_id}')),
  ('fee demand audit', (select count(*) = 1 and bool_and(outcome = 'SUCCESS')
    from finance_audit where institution_id = '{INSTITUTION_ID}' and action = 'DEMAND_CREATED' and demand_id = '{demand_id}')),
  ('payment audit', (select count(*) = 1 and bool_and(outcome = 'SUCCESS' and reason = '{reason}')
    from finance_audit where institution_id = '{INSTITUTION_ID}' and action = 'PAYMENT_SUCCEEDED' and demand_id = '{demand_id}'))
) as checks(name, passed) where passed is not true;
""",
        )

        self._require_database_checks(
            "assessment_result",
            f"""
select name from (values
  ('approved assessment mark', (select count(*) = 1 and bool_and(mark_id = '{mark_id}' and state = 'APPROVED' and mark = 85)
    from marks where institution_id = '{INSTITUTION_ID}' and examination_id = '{examination_id}' and student_id = '{student_id}')),
  ('published result version', (select count(*) = 1 and bool_and(result_id = '{result_id}' and state = 'PUBLISHED' and version = 1 and mark = 85)
    from result_versions where institution_id = '{INSTITUTION_ID}' and examination_id = '{examination_id}' and student_id = '{student_id}')),
  ('unexpired transcript', (select count(*) = 1 and bool_and(transcript_id = '{transcript_id}' and result_version_id = '{result_id}' and expires_at > now())
    from transcript_documents where institution_id = '{INSTITUTION_ID}' and student_id = '{student_id}')),
  ('result publication audit', (select count(*) = 1 from assessment_audit
    where institution_id = '{INSTITUTION_ID}' and operation = 'assessment.result.publish' and target_id = '{result_id}')),
  ('transcript generation audit', (select count(*) = 1 from assessment_audit
    where institution_id = '{INSTITUTION_ID}' and operation = 'assessment.transcript.generate' and target_id = '{transcript_id}')),
  ('result event context', (select count(*) = 1 and bool_and(payload->>'correlationId' = '{self.correlation_id}' and payload->>'traceparent' = '{self.traceparent}')
    from assessment_outbox where institution_id = '{INSTITUTION_ID}' and event_type = 'assessment.result.published' and aggregate_id = '{result_id}')),
  ('transcript event context', (select count(*) = 1 and bool_and(payload->>'correlationId' = '{self.correlation_id}' and payload->>'traceparent' = '{self.traceparent}')
    from assessment_outbox where institution_id = '{INSTITUTION_ID}' and event_type = 'assessment.transcript.generated' and aggregate_id = '{transcript_id}'))
) as checks(name, passed) where passed is not true;
""",
        )

        self._assert_lifecycle_kpi(
            "student.application.submitted",
            "application-conversion",
            "admissions_student",
            "outbox_events",
            application_id,
        )
        self._assert_lifecycle_kpi(
            "student.enrolled",
            "enrolment-total",
            "admissions_student",
            "outbox_events",
            student_id,
        )
        self._assert_lifecycle_kpi(
            "assessment.result.published",
            "results-published",
            "assessment_result",
            "assessment_outbox",
            result_id,
            automatic=True,
        )
        print("lifecycle KPI checks passed through authenticated analytics HTTP ingress")

        dup_enrolment = self._domain_request(
            201, 8082, "POST", "/api/v1/enrolments", f"journey-enrolment-{self.run_id}", enrolment_payload
        )
        if str(_json_field(dup_enrolment, "studentId")) != student_id:
            raise StackE2EError("duplicate enrolment changed the student identity")

        dup_attendance = self._domain_request(
            201,
            8083,
            "POST",
            "/api/v1/academics/attendance/marks",
            f"journey-attendance-{self.run_id}",
            attendance_payload,
        )
        if str(_json_field(dup_attendance, "markId")) != attendance_id:
            raise StackE2EError("duplicate attendance changed the mark identity")

        restart_before = _parse_json(
            self._domain_request(
                200,
                8089,
                "GET",
                f"/api/v1/analytics/kpis/results-published/{INSTITUTION_ID}",
                f"journey-restart-before-{self.run_id}",
            )
        )
        self._compose("restart", "analytics-service")
        restart_row = ""
        healthy_http = False
        for _ in range(30):
            restart_row = self._compose(
                "--profile",
                "app",
                "ps",
                "--all",
                "--format",
                "{{.Service}}|{{.State}}|{{.Health}}|{{.ExitCode}}",
                "analytics-service",
            ).strip()
            if restart_row == "analytics-service|running|healthy|0":
                h_status, _ = self._request_status(
                    "http://127.0.0.1:8089/api/v1/health", noproxy=True, attempts=1
                )
                if h_status == 200:
                    healthy_http = True
                    break
            time.sleep(1)
        if restart_row != "analytics-service|running|healthy|0" or not healthy_http:
            raise StackE2EError(f"analytics service did not recover after restart: {restart_row}")

        restart_after = _parse_json(
            self._domain_request(
                200,
                8089,
                "GET",
                f"/api/v1/analytics/kpis/results-published/{INSTITUTION_ID}",
                f"journey-restart-after-{self.run_id}",
            )
        )
        if (
            restart_before["value"] != restart_after["value"]
            or restart_before["lastEventId"] != restart_after["lastEventId"]
        ):
            raise StackE2EError("analytics restart replay changed the KPI business state")
        if restart_after["freshness"] != "FRESH":
            raise StackE2EError("analytics projection was not fresh after consumer restart")

        print("duplicate command and analytics consumer restart recovery passed")
        print(
            f"full authenticated domain lifecycle passed: student={student_id} "
            f"result={result_id} transcript={transcript_id}"
        )

    def assert_topology_e2e(self) -> None:
        self.stage = "topology_e2e"
        institution_key = f"compose-institution-{self.run_id}"
        inst_payload = json.dumps(
            {
                "name": f"Compose University {self.run_id}",
                "type": "UNIVERSITY",
                "reason": "compose synthetic topology setup",
                "mfaAssurance": "MFA_RECENT",
            }
        ).encode("utf-8")
        inst_headers = {
            **self.common_headers,
            "Idempotency-Key": institution_key,
            "Content-Type": "application/json",
            "X-Access-Reason": "compose synthetic topology setup",
        }
        status, body = self._request_status(
            f"{self.gateway_url}/api/v1/topology/institutions",
            method="POST",
            headers=inst_headers,
            data=inst_payload,
        )
        self._require_status(201, status, body)
        institution_id = str(_json_field(body, "institutionId"))
        require_uuid_values(institution_id)

        dup_status, dup_body = self._request_status(
            f"{self.gateway_url}/api/v1/topology/institutions",
            method="POST",
            headers=inst_headers,
            data=inst_payload,
        )
        self._require_status(201, dup_status, dup_body)
        if str(_json_field(dup_body, "institutionId")) != institution_id:
            raise StackE2EError("duplicate institution creation changed institutionId")

        idempotency_count = self._db_query(
            f"select count(*) from idempotency_records where idempotency_key = '{institution_key}'"
        )
        if idempotency_count != "1":
            raise StackE2EError(
                f"expected exactly one idempotency record, received {idempotency_count}"
            )

        outbox_count = self._db_query(
            f"select count(*) from outbox_events where topic = 'topology.institution.v1' "
            f"and event_key = '{institution_id}'"
        )
        if outbox_count != "1":
            raise StackE2EError(
                f"expected exactly one institution outbox row, received {outbox_count}"
            )

        audit_count = self._db_query(
            f"select count(*) from audit_records where action = 'topology.institution.create' "
            f"and target_id = '{institution_id}' and correlation_id = '{self.correlation_id}' "
            f"and traceparent = '{self.traceparent}'"
        )
        if audit_count != "1":
            raise StackE2EError(
                "expected exactly one audit row with the requested correlation and trace context, "
                f"received {audit_count}"
            )

        campus_key = f"compose-campus-{self.run_id}"
        status, body = self._request_status(
            f"{self.gateway_url}/api/v1/topology/campuses",
            method="POST",
            headers={
                **self.common_headers,
                "Idempotency-Key": campus_key,
                "Content-Type": "application/json",
            },
            data=json.dumps(
                {
                    "institutionId": institution_id,
                    "name": f"Main Campus {self.run_id}",
                    "reason": "compose synthetic topology setup",
                    "mfaAssurance": "MFA_RECENT",
                }
            ).encode("utf-8"),
        )
        self._require_status(201, status, body)
        campus_id = str(_json_field(body, "campusId"))
        require_uuid_values(campus_id)

        status, body = self._request_status(
            f"{self.gateway_url}/api/v1/topology/campuses?institutionId={institution_id}&limit=25",
            headers={**self.common_headers, "X-Access-Reason": "compose synthetic topology read"},
        )
        self._require_status(200, status, body)
        items = _json_field(body, "items")
        if not any(item.get("campusId") == campus_id for item in items):
            raise StackE2EError("created campus was not returned by topology campuses list")

        published_count = "0"
        for _ in range(15):
            published_count = self._db_query(
                f"select count(*) from outbox_events where topic = 'topology.campus.v1' "
                f"and event_key = '{campus_id}' and published_at is not null"
            )
            if published_count == "1":
                break
            time.sleep(1)
        if published_count != "1":
            raise StackE2EError(
                f"expected exactly one published campus outbox row, received {published_count}"
            )

        kafka_result = self._compose(
            "exec",
            "-T",
            "kafka",
            "/opt/kafka/bin/kafka-console-consumer.sh",
            "--bootstrap-server",
            "kafka:9092",
            "--topic",
            "topology.campus.v1",
            "--from-beginning",
            "--timeout-ms",
            "5000",
            check=False,
        )
        for line in kafka_result.splitlines():
            try:
                event = json.loads(line)
            except json.JSONDecodeError:
                continue
            if event.get("aggregateId") != campus_id:
                continue
            if (
                event.get("correlationId") != self.correlation_id
                or event.get("traceparent") != self.traceparent
                or (event.get("data") or {}).get("campusId") != campus_id
            ):
                raise StackE2EError("campus event on Kafka did not match expected context")
            break
        else:
            raise StackE2EError("campus event was not observed on Kafka")

        print(f"authenticated topology E2E passed: institution={institution_id} campus={campus_id}")

    def run(self) -> None:
        self.assert_compose_managed_apps()
        self.assert_domain_authentication_boundaries()

        self.stage = "keycloak_token"
        access_token = self._fetch_token("provider-admin")
        self.common_headers = {
            "Authorization": f"Bearer {access_token}",
            "X-Correlation-Id": self.correlation_id,
            "traceparent": self.traceparent,
        }

        self.assert_mailpit_notice_delivery()
        self.assert_admin_control_plane()
        self.assert_privacy_http_flow()

        self.stage = "gateway_auth_smoke"
        status, body = self._request_status(f"{self.gateway_url}/api/v1/health")
        self._require_status(200, status, body)
        if _json_field(body, "status") != "UP":
            raise StackE2EError("gateway health status is not UP")

        status, body = self._request_status(
            f"{self.gateway_url}/api/v1/topology/institutions",
            headers={"Authorization": "Bearer not.a.jwt"},
        )
        self._require_status(401, status, body)
        if _json_field(body, "errorName") != "INVALID_TOKEN":
            raise StackE2EError("invalid token did not return INVALID_TOKEN")

        status, body = self._request_status(
            f"{self.gateway_url}/api/v1/topology/institutions",
            headers=self.common_headers,
        )
        self._require_status(422, status, body)
        if _json_field(body, "errorName") != "REASON_REQUIRED":
            raise StackE2EError("missing reason did not return REASON_REQUIRED")

        self.assert_full_domain_journey()
        self.assert_topology_e2e()


def main(argv: list[str] | None = None) -> int:
    """Run Compose stack end-to-end verification."""
    parser = argparse.ArgumentParser(description="Run Compose stack end-to-end verification.")
    parser.parse_args(argv)

    correlation_id = os.environ.get("TELEMETRY_SMOKE_CORRELATION_ID") or str(uuid.uuid4())
    require_uuid_values(correlation_id)
    traceparent = f"00-{secrets.token_hex(16)}-{secrets.token_hex(8)}-01"
    compose_cmd = [
        "docker",
        "compose",
        "-p",
        os.environ.get("COMPOSE_PROJECT_NAME", "placement-portal-local"),
        "-f",
        os.environ.get("COMPOSE_FILE", "compose.yaml"),
    ]
    runner = StackE2ERunner(
        gateway_url=os.environ.get("GATEWAY_URL", "http://localhost:8080"),
        keycloak_url=os.environ.get("KEYCLOAK_URL", "http://localhost:8180"),
        compose_cmd=compose_cmd,
        correlation_id=correlation_id,
        traceparent=traceparent,
        run_id=uuid.uuid4().hex[:12],
    )
    try:
        runner.run()
    except (
        StackE2EError,
        OSError,
        json.JSONDecodeError,
        KeyError,
        ValueError,
        subprocess.SubprocessError,
    ) as exc:
        print(f"stack e2e failed: stage={runner.stage} error={exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
