#!/usr/bin/env bash
set -Eeuo pipefail

stage='bootstrap'
stack_e2e_error() {
  local status=$?
  trap - ERR
  printf 'stack e2e failed: stage=%s line=%s status=%s command=%s\n' \
    "$stage" "$1" "$status" "$2" >&2
  exit "$status"
}
trap 'stack_e2e_error "$LINENO" "$BASH_COMMAND"' ERR

gateway_url="${GATEWAY_URL:-http://localhost:8080}"
keycloak_url="${KEYCLOAK_URL:-http://localhost:8180}"
compose=(docker compose -p "${COMPOSE_PROJECT_NAME:-placement-portal-local}" -f "${COMPOSE_FILE:-compose.yaml}")
work_dir="$(mktemp -d)"
trap 'rm -rf "$work_dir"' EXIT

domain_probes=(
  'admissions-student-service|8082|GET|/api/v1/applications/00000000-0000-0000-0000-000000000111'
  'academics-attendance-service|8083|GET|/api/v1/academics/attendance/shortages/00000000-0000-0000-0000-000000000121'
  'finance-service|8084|POST|/api/v1/finance/demands'
  'assessment-result-service|8085|GET|/api/v1/assessment/results/00000000-0000-0000-0000-000000000001/00000000-0000-0000-0000-000000000161'
  'communication-service|8086|POST|/api/v1/notices'
  'document-service|8087|GET|/api/v1/documents/00000000-0000-0000-0000-000000000181/download'
  'analytics-service|8089|GET|/api/v1/analytics/kpis/enrolment-total/00000000-0000-0000-0000-000000000001'
)

assert_compose_managed_apps() {
  local project rows row service state health exit_code container labels probe
  local services=(gateway-service platform-access-service)
  for probe in "${domain_probes[@]}"; do
    services+=("${probe%%|*}")
  done
  project="$("${compose[@]}" config --format json | python3 -c 'import json, sys; print(json.load(sys.stdin)["name"])')"
  rows="$("${compose[@]}" --profile app ps --all --format '{{.Service}}|{{.State}}|{{.Health}}|{{.ExitCode}}|{{.Name}}')"
  for service in "${services[@]}"; do
    row="$(printf '%s\n' "$rows" | awk -F '|' -v service="$service" '$1 == service { print; exit }')"
    [[ -n "$row" ]] || { echo "missing Compose-managed app service: $service" >&2; exit 1; }
    IFS='|' read -r _ state health exit_code container <<<"$row"
    [[ "$state" == running && "$health" == healthy && "$exit_code" == 0 ]] || {
      echo "app service is not healthy under Compose: $service ($row)" >&2
      exit 1
    }
    labels="$(docker inspect --format '{{index .Config.Labels "com.docker.compose.project"}}|{{index .Config.Labels "com.docker.compose.service"}}' "$container")"
    [[ "$labels" == "$project|$service" ]] || {
      echo "app container is not Compose-managed: $container" >&2
      exit 1
    }
  done
}

db_query() {
  local sql="$1"
  local database="${2:-platform_access}"
  stage="database query ($database)"
  printf "set statement_timeout = '5s';\nset default_transaction_read_only = on;\n%s\n" "$sql" |
    "${compose[@]}" exec -T postgres sh -c \
    'PGCONNECT_TIMEOUT=5 PGPASSWORD="${POSTGRES_PASSWORD:-example-only-change-me}" psql -XqAt -v ON_ERROR_STOP=1 -h 127.0.0.1 -U "${POSTGRES_USER:-placement}" -d "$1"' sh "$database"
}

require_database_checks() {
  local database="$1"
  local failures
  failures="$(db_query "$(cat)" "$database")"
  if [[ -n "$failures" ]]; then
    printf 'lifecycle database checks failed in %s:\n%s\n' "$database" "$failures" >&2
    exit 1
  fi
}

require_uuid_values() {
  local value
  for value in "$@"; do
    [[ "$value" =~ ^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$ ]] || {
      echo "expected a canonical UUID for lifecycle evidence" >&2
      exit 1
    }
  done
}

json_field() {
  python3 - "$1" "$2" <<'PY'
import json
import sys

with open(sys.argv[1], encoding="utf-8") as source:
    value = json.load(source)[sys.argv[2]]
print(value)
PY
}

request_status() {
  local output="$1"
  shift
  local status
  # shortcut: three attempts cover transient local startup blips; increase when measured failures exceed this bound.
  for attempt in 1 2 3; do
    rm -f "$output"
    if status="$(curl -sS --connect-timeout 5 --max-time 15 -o "$output" -w '%{http_code}' "$@")"; then
      printf '%s' "$status"
      return 0
    fi
    if (( attempt < 3 )); then
      sleep 1
    fi
  done
  : >"$output"
  printf '000'
}

require_status() {
  local expected="$1"
  local actual="$2"
  local response="$3"
  if [[ "$actual" != "$expected" ]]; then
    echo "expected HTTP $expected, received HTTP $actual" >&2
    sed -n '1,80p' "$response" >&2
    exit 1
  fi
}

assert_domain_authentication_boundaries() {
  local probe service port method path published_port response status
  local institution='00000000-0000-0000-0000-000000000001'
  local -a request
  for probe in "${domain_probes[@]}"; do
    IFS='|' read -r service port method path <<<"$probe"
    published_port="$("${compose[@]}" --profile app port "$service" "$port")"
    [[ "$published_port" == "0.0.0.0:$port" || "$published_port" == "127.0.0.1:$port" ]] || {
      echo "expected $service on local TCP port $port, found $published_port" >&2
      exit 1
    }
    request=(--noproxy 127.0.0.1 -X "$method" -H "X-Institution-Id: $institution"
      -H 'X-Access-Reason: synthetic authentication boundary')
    if [[ "$method" == POST ]]; then
      request+=(-H 'Idempotency-Key: synthetic-authentication-boundary' -H 'Content-Type: application/json' --data '{}')
    fi
    response="$work_dir/${service}-unauthenticated.json"
    status="$(request_status "$response" "${request[@]}" "http://127.0.0.1:${port}${path}")"
    [[ "$status" == 401 ]] || {
      echo "expected HTTP 401 for unauthenticated $service $method $path, received HTTP $status" >&2
      exit 1
    }
  done
  echo "domain authentication boundaries passed"
}

assert_mailpit_notice_delivery() {
  local institution='00000000-0000-0000-0000-000000000001'
  local key="compose-notice-$run_id"
  local recipient="compose-$run_id@example.invalid"
  local response status message_count
  response="$work_dir/notice.json"
  status="$(request_status "$response" --noproxy 127.0.0.1 \
    "${common_headers[@]}" \
    -H "X-Institution-Id: $institution" \
    -H 'X-Access-Reason: compose synthetic notice delivery' \
    -H 'X-MFA-Assurance: MFA_RECENT' \
    -H "Idempotency-Key: $key" \
    -H 'Content-Type: application/json' \
    -X POST "http://127.0.0.1:8086/api/v1/notices" \
    --data "{\"institutionId\":\"$institution\",\"templateName\":\"compose-smoke\",\"templateVersion\":1,\"audience\":\"synthetic\",\"subject\":\"Compose notice $run_id\",\"body\":\"Synthetic Mailpit delivery\",\"recipients\":[{\"subjectReference\":\"student-$run_id\",\"channel\":\"EMAIL\",\"destination\":\"$recipient\"}]}")"
  require_status 201 "$status" "$response"
  message_count="$(curl -fsS --noproxy 127.0.0.1 http://127.0.0.1:8025/api/v1/messages \
    | python3 -c 'import json, sys; print(json.load(sys.stdin)["messages_count"])')"
  [[ "$message_count" -ge 1 ]] || {
    echo "Mailpit did not receive the synthetic notice" >&2
    exit 1
  }
  echo "authenticated communication delivery passed: recipient=$recipient messages=$message_count"
}

assert_admin_control_plane() {
  local institution='00000000-0000-0000-0000-000000000001'
  local base='http://127.0.0.1:8090/api/v1/admin'
  local response status replay_key replay_body duplicate

  response="$work_dir/admin-scope.json"
  status="$(request_status "$response" --noproxy 127.0.0.1 "${common_headers[@]}" \
    -H 'X-Access-Reason: compose admin scope read' \
    "$base/control-plane/scope?institutionId=$institution")"
  require_status 200 "$status" "$response"
  [[ "$(json_field "$response" scope)" == "$institution" ]] || {
    echo 'provider admin did not receive the requested institution control-plane scope' >&2
    exit 1
  }

  for endpoint in health idp kafka kpis dashboards; do
    response="$work_dir/admin-$endpoint.json"
    status="$(request_status "$response" --noproxy 127.0.0.1 "${common_headers[@]}" \
      -H 'X-Access-Reason: compose admin control-plane read' "$base/control-plane/$endpoint")"
    require_status 200 "$status" "$response"
  done

  response="$work_dir/admin-audit.json"
  status="$(request_status "$response" --noproxy 127.0.0.1 "${common_headers[@]}" \
    -H 'X-Access-Reason: compose admin audit read' \
    "$base/audit?from=2025-01-01T00:00:00Z&to=2025-01-01T00:01:00Z&limit=10&scope=GLOBAL_PROVIDER")"
  [[ "$status" == 200 || "$status" == 503 ]] || {
    echo "unexpected admin audit status: $status" >&2
    sed -n '1,80p' "$response" >&2
    exit 1
  }

  replay_key="compose-admin-replay-$run_id"
  replay_body="{\"scope\":\"INSTITUTION\",\"institutionId\":\"$institution\",\"dlqRecordId\":\"00000000-0000-0000-0000-000000000991\"}"
  response="$work_dir/admin-replay.json"
  status="$(request_status "$response" --noproxy 127.0.0.1 "${common_headers[@]}" \
    -H 'X-Access-Reason: compose admin replay' -H 'X-MFA-Assurance: MFA_RECENT' \
    -H "Idempotency-Key: $replay_key" -H 'Content-Type: application/json' \
    -X POST "$base/reliability/replay" --data "$replay_body")"
  require_status 202 "$status" "$response"
  replay_command_id="$(json_field "$response" commandId)"
  duplicate="$work_dir/admin-replay-duplicate.json"
  status="$(request_status "$duplicate" --noproxy 127.0.0.1 "${common_headers[@]}" \
    -H 'X-Access-Reason: compose admin replay' -H 'X-MFA-Assurance: MFA_RECENT' \
    -H "Idempotency-Key: $replay_key" -H 'Content-Type: application/json' \
    -X POST "$base/reliability/replay" --data "$replay_body")"
  require_status 202 "$status" "$duplicate"
  [[ "$(json_field "$duplicate" commandId)" == "$replay_command_id" ]] || {
    echo 'admin replay idempotency returned a different command' >&2
    exit 1
  }
  echo "admin control-plane E2E passed: replay=$replay_command_id"
}

assert_privacy_http_flow() {
  local institution='00000000-0000-0000-0000-000000000001'
  local challenge='00000000-0000-0000-0000-0000000000c1'
  local base='http://127.0.0.1:8088/api/v1'
  local response status subject_token verification_id request_id duplicate_request_id
  local artifact_id duplicate_artifact_id capability downloaded_bytes
  local policy_body='{"policyId":"compose-policy-'"$run_id"'","purpose":"privacy","noticeVersion":"v1","retentionClass":"short","legalBases":["consent"],"consentRequired":false,"active":true}'
  local -a subject_headers

  response="$work_dir/privacy-policy.json"
  status="$(request_status "$response" --noproxy 127.0.0.1 "${common_headers[@]}" \
    -H 'X-Access-Reason: compose privacy policy' -H "Idempotency-Key: compose-privacy-policy-$run_id" \
    -H 'Content-Type: application/json' -X POST "$base/admin/privacy/policies" \
    --data "{\"institutionId\":\"$institution\",\"record\":$policy_body}")"
  require_status 201 "$status" "$response"

  response="$work_dir/privacy-token.json"
  status="$(request_status "$response" -X POST \
    "$keycloak_url/realms/placement-portal-local/protocol/openid-connect/token" \
    -H 'Content-Type: application/x-www-form-urlencoded' \
    --data-urlencode 'grant_type=password' --data-urlencode 'client_id=placement-portal-api' \
    --data-urlencode 'username=privacy-subject' --data-urlencode 'password=example-only-change-me')"
  require_status 200 "$status" "$response"
  subject_token="$(json_field "$response" access_token)"
  subject_headers=(-H "Authorization: Bearer $subject_token" -H "X-Correlation-Id: $correlation_id" -H "traceparent: $traceparent")

  response="$work_dir/privacy-verification.json"
  status="$(request_status "$response" --noproxy 127.0.0.1 "${subject_headers[@]}" \
    -H "Idempotency-Key: compose-privacy-verification-$run_id" -H 'Content-Type: application/json' \
    -X POST "$base/privacy/verifications" \
    --data "{\"institutionId\":\"$institution\",\"challengeId\":\"$challenge\"}")"
  require_status 201 "$status" "$response"
  verification_id="$(json_field "$response" verificationId)"
  require_uuid_values "$verification_id"

  response="$work_dir/privacy-request.json"
  status="$(request_status "$response" --noproxy 127.0.0.1 "${subject_headers[@]}" \
    -H "Idempotency-Key: compose-privacy-request-$run_id" -H 'Content-Type: application/json' \
    -X POST "$base/privacy/requests/access" \
    --data "{\"institutionId\":\"$institution\",\"verificationId\":\"$verification_id\"}")"
  require_status 201 "$status" "$response"
  request_id="$(json_field "$response" requestId)"
  require_uuid_values "$request_id"
  duplicate_request="$work_dir/privacy-request-duplicate.json"
  status="$(request_status "$duplicate_request" --noproxy 127.0.0.1 "${subject_headers[@]}" \
    -H "Idempotency-Key: compose-privacy-request-$run_id" -H 'Content-Type: application/json' \
    -X POST "$base/privacy/requests/access" \
    --data "{\"institutionId\":\"$institution\",\"verificationId\":\"$verification_id\"}")"
  require_status 201 "$status" "$duplicate_request"
  duplicate_request_id="$(json_field "$duplicate_request" requestId)"
  [[ "$duplicate_request_id" == "$request_id" ]] || { echo 'privacy request retry returned a different request' >&2; exit 1; }

  response="$work_dir/privacy-approval.json"
  status="$(request_status "$response" --noproxy 127.0.0.1 "${common_headers[@]}" \
    -H 'X-Access-Reason: compose privacy approval' -H "Idempotency-Key: compose-privacy-approval-$run_id" \
    -H 'Content-Type: application/json' -X POST "$base/admin/privacy/requests/$request_id/approve" \
    --data "{\"institutionId\":\"$institution\"}")"
  require_status 200 "$status" "$response"
  [[ "$(json_field "$response" status)" == APPROVED ]] || { echo 'privacy approval did not complete' >&2; exit 1; }

  response="$work_dir/privacy-export.json"
  status="$(request_status "$response" --noproxy 127.0.0.1 "${common_headers[@]}" \
    -H 'X-Access-Reason: compose privacy export' -H "Idempotency-Key: compose-privacy-export-$run_id" \
    -H 'Content-Type: application/json' -X POST "$base/admin/privacy/requests/$request_id/export" \
    --data "{\"institutionId\":\"$institution\",\"format\":\"JSON\"}")"
  require_status 201 "$status" "$response"
  artifact_id="$(json_field "$response" artifactId)"
  capability="$(json_field "$response" downloadCapability)"
  require_uuid_values "$artifact_id"
  duplicate_artifact="$work_dir/privacy-export-duplicate.json"
  status="$(request_status "$duplicate_artifact" --noproxy 127.0.0.1 "${common_headers[@]}" \
    -H 'X-Access-Reason: compose privacy export' -H "Idempotency-Key: compose-privacy-export-$run_id" \
    -H 'Content-Type: application/json' -X POST "$base/admin/privacy/requests/$request_id/export" \
    --data "{\"institutionId\":\"$institution\",\"format\":\"JSON\"}")"
  require_status 201 "$status" "$duplicate_artifact"
  duplicate_artifact_id="$(json_field "$duplicate_artifact" artifactId)"
  [[ "$duplicate_artifact_id" == "$artifact_id" ]] || { echo 'privacy export retry returned a different artifact' >&2; exit 1; }

  response="$work_dir/privacy-download.json"
  status="$(request_status "$response" --noproxy 127.0.0.1 "${subject_headers[@]}" \
    -H "X-Download-Capability: $capability" \
    "$base/privacy/requests/$request_id/artifacts/$artifact_id")"
  require_status 200 "$status" "$response"
  downloaded_bytes="$(wc -c <"$response" | tr -d ' ')"
  [[ "$downloaded_bytes" -ge 100 ]] || { echo "privacy export download was unexpectedly small: $downloaded_bytes bytes" >&2; exit 1; }
  echo "privacy HTTP E2E passed: request=$request_id artifact=$artifact_id bytes=$downloaded_bytes"
}

assert_compose_managed_apps
assert_domain_authentication_boundaries

token_response="$work_dir/token.json"
token_status="$(request_status "$token_response" -X POST \
  "$keycloak_url/realms/placement-portal-local/protocol/openid-connect/token" \
  -H 'Content-Type: application/x-www-form-urlencoded' \
  --data-urlencode 'grant_type=password' \
  --data-urlencode 'client_id=placement-portal-api' \
  --data-urlencode 'username=provider-admin' \
  --data-urlencode 'password=example-only-change-me')"
[[ "$token_status" == 200 ]] || { echo "local Keycloak token request returned HTTP $token_status" >&2; exit 1; }
access_token="$(json_field "$token_response" access_token)"
run_id="$(python3 -c 'import uuid; print(uuid.uuid4().hex[:12])')"
correlation_id="${TELEMETRY_SMOKE_CORRELATION_ID:-$(python3 -c 'import uuid; print(uuid.uuid4())')}"
require_uuid_values "$correlation_id"
traceparent="00-$(python3 -c 'import secrets; print(secrets.token_hex(16))')-$(python3 -c 'import secrets; print(secrets.token_hex(8))')-01"

common_headers=(
  -H "Authorization: Bearer $access_token"
  -H "X-Correlation-Id: $correlation_id"
  -H "traceparent: $traceparent"
)

assert_mailpit_notice_delivery
assert_admin_control_plane
assert_privacy_http_flow
stage='full-domain-journey'

domain_request() {
  local output="$1"
  local expected="$2"
  local port="$3"
  local method="$4"
  local path="$5"
  local key="$6"
  local body="${7:-}"
  local status
  local -a request=(--noproxy 127.0.0.1 "${common_headers[@]}"
    -H 'X-Institution-Id: 00000000-0000-0000-0000-000000000001'
    -H 'X-Access-Reason: compose synthetic lifecycle journey'
    -H "Idempotency-Key: $key" -X "$method")
  if [[ -n "$body" ]]; then
    request+=(-H 'Content-Type: application/json' --data "$body")
  fi
  stage="HTTP $method $path"
  status="$(request_status "$output" "${request[@]}" "http://127.0.0.1:${port}${path}")"
  require_status "$expected" "$status" "$output"
}

assert_lifecycle_kpi() {
  local institution="$1" type="$2" kpi="$3" database="$4" source="$5" aggregate="$6"
  local automatic="${7:-false}"
  local before="$work_dir/kpi-$kpi-before.json" after="$work_dir/kpi-$kpi-after.json"
  local event="$work_dir/kpi-$kpi-event.json" accepted="$work_dir/kpi-$kpi-ingress.json"
  local path="/api/v1/analytics/kpis/$kpi/$institution" event_id

  db_query "select jsonb_build_object('eventId', event_id, 'type', payload->'type',
      'institutionId', payload->'institutionId', 'occurredAt', payload->'time',
      'correlationId', payload->'correlationId', 'data', '{}'::jsonb)
    from $source where payload->>'aggregateId' = '$aggregate' and payload->>'type' = '$type'
      and payload->>'institutionId' = '$institution' and payload->>'correlationId' = '$correlation_id'" "$database" >"$event"
  event_id="$(json_field "$event" eventId)"
  require_uuid_values "$event_id"

  domain_request "$before" 200 8089 GET "$path" "journey-kpi-before-$kpi-$run_id"
  # Kafka may have applied an automatic source event before this duplicate-safe
  # ingress check; the validation below accepts either outcome without double count.
  if [[ "$automatic" == true ]]; then
    for _ in $(seq 1 15); do
      [[ "$(json_field "$before" lastEventId)" == "$event_id" ]] && break
      sleep 1
      domain_request "$before" 200 8089 GET "$path" "journey-kpi-before-$kpi-$run_id"
    done
  fi
  domain_request "$accepted" 202 8089 POST /api/v1/analytics/events "journey-kpi-ingress-$kpi-$run_id" "$(cat "$event")"
  domain_request "$after" 200 8089 GET "$path" "journey-kpi-after-$kpi-$run_id"
  python3 - "$before" "$accepted" "$after" "$kpi" "$institution" "$event_id" "$automatic" <<'PY'
import json
import sys
from decimal import Decimal
from pathlib import Path

before, accepted, after = [json.loads(Path(path).read_text(encoding="utf-8"), parse_float=Decimal) for path in sys.argv[1:4]]
kpi, institution, event_id, automatic = sys.argv[4:]
if any(snapshot["institutionId"] != institution or snapshot["kpiId"] != kpi for snapshot in (before, after)):
    raise SystemExit(f"unexpected lifecycle KPI scope for {kpi}")
allowed_outcomes = {"APPLIED"} if automatic != "true" else {"APPLIED", "DUPLICATE"}
applied_response = accepted["applied"] is True and accepted["outcome"] == "APPLIED"
duplicate_response = accepted["applied"] is False and accepted["outcome"] == "DUPLICATE"
if (not applied_response and not duplicate_response) or accepted["outcome"] not in allowed_outcomes:
    raise SystemExit(f"lifecycle event was not applied to {kpi}")
if applied_response and accepted.get("kpiId") != kpi:
    raise SystemExit(f"lifecycle event was applied to the wrong KPI: {kpi}")
if (after["value"] < before["value"] or after["value"] > before["value"] + 1) or after["freshness"] != "FRESH" or after["lastEventId"] != event_id:
    raise SystemExit(f"lifecycle KPI {kpi} did not increase by one with a fresh source event")
if automatic != "true" and after["value"] != before["value"] + 1:
    raise SystemExit(f"lifecycle KPI {kpi} did not increase by one through HTTP ingress")
if automatic == "true" and applied_response and after["value"] != before["value"] + 1:
    raise SystemExit(f"lifecycle KPI {kpi} applied without increasing exactly once")
PY
  require_database_checks analytics <<SQL
select '$kpi event correlation' where not exists (
  select 1 from analytics_events where event_id = '$event_id' and institution_id = '$institution'
    and event_type = '$type' and correlation_id = '$correlation_id' and processed
);
SQL
}

assert_full_domain_journey() {
  local institution='00000000-0000-0000-0000-000000000001'
  local faculty_subject='00000000-0000-0000-0000-0000000000f1'
  local programme_response cycle_response application_response transition_response enrolment_response
  local year_response term_response curriculum_response course_response offering_response registration_response
  local session_response mark_response fee_response demand_response scheme_response examination_response
  local result_response transcript_response eligibility_response attendance_response payment_response
  local programme_id cycle_id application_id student_id year_id term_id curriculum_id course_id offering_id
  local session_id scheme_id examination_id mark_id result_id transcript_id registration_id attendance_id demand_id payment_id
  local today starts ends
  local reason='compose synthetic lifecycle journey'

  year_response="$work_dir/journey-year.json"
  term_response="$work_dir/journey-term.json"
  programme_response="$work_dir/journey-programme.json"
  curriculum_response="$work_dir/journey-curriculum.json"
  course_response="$work_dir/journey-course.json"
  offering_response="$work_dir/journey-offering.json"
  cycle_response="$work_dir/journey-cycle.json"
  application_response="$work_dir/journey-application.json"
  enrolment_response="$work_dir/journey-enrolment.json"
  registration_response="$work_dir/journey-registration.json"
  session_response="$work_dir/journey-session.json"
  attendance_response="$work_dir/journey-attendance.json"
  mark_response="$work_dir/journey-mark.json"
  fee_response="$work_dir/journey-fee.json"
  payment_response="$work_dir/journey-payment.json"
  eligibility_response="$work_dir/journey-eligibility.json"
  scheme_response="$work_dir/journey-scheme.json"
  examination_response="$work_dir/journey-examination.json"
  result_response="$work_dir/journey-result.json"
  transcript_response="$work_dir/journey-transcript.json"
  local response_path
  local -a response_paths=("$year_response" "$term_response" "$programme_response" "$curriculum_response"
    "$course_response" "$offering_response" "$cycle_response" "$application_response" "$enrolment_response"
    "$registration_response" "$session_response" "$attendance_response" "$mark_response" "$fee_response" "$payment_response" "$eligibility_response" "$scheme_response"
    "$examination_response" "$result_response" "$transcript_response")
  for response_path in "${response_paths[@]}"; do
    [[ -n "$response_path" ]] || { echo "lifecycle response path is empty" >&2; exit 1; }
  done

  today="$(python3 -c 'from datetime import date; print(date.today().isoformat())')"
  starts="$(python3 -c 'from datetime import date,timedelta; print((date.today()-timedelta(days=1)).isoformat())')"
  ends="$(python3 -c 'from datetime import date,timedelta; print((date.today()+timedelta(days=30)).isoformat())')"

  domain_request "$year_response" 201 8083 POST /api/v1/academics/years "journey-year-$run_id" \
    "{\"institutionId\":\"$institution\",\"name\":\"Journey Year $run_id\",\"startsOn\":\"$starts\",\"endsOn\":\"$ends\"}"
  year_id="$(json_field "$year_response" id)"
  domain_request "$term_response" 201 8083 POST /api/v1/academics/terms "journey-term-$run_id" \
    "{\"institutionId\":\"$institution\",\"yearId\":\"$year_id\",\"name\":\"Journey Term $run_id\",\"startsOn\":\"$starts\",\"endsOn\":\"$ends\"}"
  term_id="$(json_field "$term_response" id)"
  domain_request "$programme_response" 201 8083 POST /api/v1/academics/programmes "journey-programme-$run_id" \
    "{\"institutionId\":\"$institution\",\"code\":\"JNY-$run_id\",\"name\":\"Synthetic Journey\"}"
  programme_id="$(json_field "$programme_response" id)"
  domain_request "$curriculum_response" 201 8083 POST /api/v1/academics/curricula "journey-curriculum-$run_id" \
    "{\"institutionId\":\"$institution\",\"programmeId\":\"$programme_id\",\"version\":\"1\",\"active\":true}"
  curriculum_id="$(json_field "$curriculum_response" id)"
  domain_request "$course_response" 201 8083 POST /api/v1/academics/courses "journey-course-$run_id" \
    "{\"institutionId\":\"$institution\",\"code\":\"JNY101-$run_id\",\"name\":\"Synthetic Course\",\"credits\":3,\"prerequisites\":[]}"
  course_id="$(json_field "$course_response" id)"
  domain_request "$offering_response" 201 8083 POST /api/v1/academics/offerings "journey-offering-$run_id" \
    "{\"institutionId\":\"$institution\",\"termId\":\"$term_id\",\"courseId\":\"$course_id\",\"curriculumId\":\"$curriculum_id\",\"section\":\"A\",\"capacity\":30,\"facultySubject\":\"$faculty_subject\"}"
  offering_id="$(json_field "$offering_response" id)"

  domain_request "$cycle_response" 201 8082 POST /api/v1/admissions/cycles "journey-cycle-$run_id" \
    "{\"institutionId\":\"$institution\",\"name\":\"Synthetic Cycle $run_id\",\"opensAt\":\"${starts}T00:00:00Z\",\"closesAt\":\"${ends}T23:59:59Z\"}"
  cycle_id="$(json_field "$cycle_response" cycleId)"
  domain_request "$application_response" 201 8082 POST /api/v1/applications "journey-application-$run_id" \
    "{\"institutionId\":\"$institution\",\"cycleId\":\"$cycle_id\",\"programmeId\":\"$programme_id\",\"applicantReference\":\"synthetic-$run_id\",\"documentIds\":[]}"
  application_id="$(json_field "$application_response" applicationId)"
  [[ "$(json_field "$application_response" state)" == SUBMITTED ]]
  for transition in START_REVIEW VERIFY OFFER ACCEPT; do
    transition_response="$work_dir/journey-$transition.json"
    domain_request "$transition_response" 200 8082 POST "/api/v1/applications/$application_id/transitions" "journey-transition-$transition-$run_id" \
      "{\"institutionId\":\"$institution\",\"action\":\"$transition\",\"requestedItems\":[],\"reason\":\"$reason\"}"
  done
  enrolment_response="$work_dir/journey-enrolment.json"
  domain_request "$enrolment_response" 201 8082 POST /api/v1/enrolments "journey-enrolment-$run_id" \
    "{\"applicationId\":\"$application_id\",\"institutionId\":\"$institution\",\"operatingInstitutionId\":\"$institution\",\"awardingInstitutionId\":\"$institution\"}"
  student_id="$(json_field "$enrolment_response" studentId)"

  domain_request "$registration_response" 201 8083 POST /api/v1/academics/registrations "journey-registration-$run_id" \
    "{\"institutionId\":\"$institution\",\"studentId\":\"$student_id\",\"offeringId\":\"$offering_id\"}"
  registration_id="$(json_field "$registration_response" id)"
  domain_request "$session_response" 201 8083 POST /api/v1/academics/attendance/sessions "journey-session-$run_id" \
    "{\"institutionId\":\"$institution\",\"offeringId\":\"$offering_id\",\"sessionDate\":\"$today\"}"
  session_id="$(json_field "$session_response" id)"
  domain_request "$attendance_response" 201 8083 POST /api/v1/academics/attendance/marks "journey-attendance-$run_id" \
    "{\"institutionId\":\"$institution\",\"sessionId\":\"$session_id\",\"studentId\":\"$student_id\",\"status\":\"PRESENT\"}"
  attendance_id="$(json_field "$attendance_response" markId)"

  domain_request "$fee_response" 201 8084 POST /api/v1/finance/fee-structures "journey-fee-$run_id" \
    "{\"institutionId\":\"$institution\",\"academicTermId\":\"$term_id\",\"name\":\"Synthetic Fee\",\"amount\":\"1000.00\",\"reason\":\"$reason\"}"
  domain_request "$eligibility_response" 200 8084 POST /api/v1/finance/eligibility "journey-eligibility-$run_id" \
    "{\"institutionId\":\"$institution\",\"academicTermId\":\"$term_id\",\"studentId\":\"$student_id\",\"eligible\":true,\"validUntil\":\"$ends\",\"reason\":\"$reason\"}"
  [[ "$(json_field "$eligibility_response" status)" == APPLIED ]] || {
    echo "finance eligibility was not applied" >&2
    exit 1
  }
  for _ in $(seq 1 15); do
    demand_response="$work_dir/journey-demand.json"
    demand_status="$(request_status "$demand_response" --noproxy 127.0.0.1 "${common_headers[@]}" -H 'X-Access-Reason: compose synthetic lifecycle journey' -H "Idempotency-Key: journey-demand-$run_id" -H 'Content-Type: application/json' -X POST http://127.0.0.1:8084/api/v1/finance/demands --data "{\"institutionId\":\"$institution\",\"studentId\":\"$student_id\",\"academicTermId\":\"$term_id\",\"amount\":\"1000.00\",\"concession\":\"0.00\",\"dueDate\":\"$ends\",\"reason\":\"$reason\"}")"
    [[ "$demand_status" == 201 ]] && break
    sleep 1
  done
  require_status 201 "$demand_status" "$demand_response"
  demand_id="$(json_field "$demand_response" demandId)"
  domain_request "$payment_response" 200 8084 POST /api/v1/finance/payments "journey-payment-$run_id" \
    "{\"institutionId\":\"$institution\",\"demandId\":\"$demand_id\",\"amount\":\"1000.00\",\"outcome\":\"SUCCESS\",\"providerReference\":\"local-journey-$run_id\",\"reason\":\"$reason\"}"
  payment_id="$(json_field "$payment_response" paymentId)"
  [[ "$(json_field "$payment_response" status)" == SUCCEEDED ]] || {
    echo "synthetic lifecycle payment did not succeed" >&2
    exit 1
  }

  domain_request "$scheme_response" 200 8085 POST /api/v1/assessment/schemes "journey-scheme-$run_id" \
    "{\"institutionId\":\"$institution\",\"name\":\"Synthetic Scheme\",\"passMark\":\"40\",\"maxMark\":\"100\",\"reason\":\"$reason\"}"
  scheme_id="$(json_field "$scheme_response" schemeId)"
  domain_request "$examination_response" 200 8085 POST /api/v1/assessment/examinations "journey-exam-$run_id" \
    "{\"institutionId\":\"$institution\",\"schemeId\":\"$scheme_id\",\"courseId\":\"$course_id\",\"termId\":\"$term_id\",\"startsAt\":\"${today}T09:00:00Z\",\"reason\":\"$reason\"}"
  examination_id="$(json_field "$examination_response" examinationId)"
  domain_request "$mark_response" 200 8085 POST /api/v1/assessment/marks "journey-assessment-mark-$run_id" \
    "{\"institutionId\":\"$institution\",\"examinationId\":\"$examination_id\",\"studentId\":\"$student_id\",\"mark\":\"85\",\"reason\":\"$reason\",\"componentMarks\":{}}"
  mark_id="$(json_field "$mark_response" markId)"
  for state in REVIEWED MODERATED APPROVED; do
    domain_request "$work_dir/journey-mark-$state.json" 200 8085 POST "/api/v1/assessment/marks/$institution/$examination_id/$student_id/$state" "journey-mark-$state-$run_id" '{}'
  done
  domain_request "$result_response" 200 8085 POST "/api/v1/assessment/results/$institution/$examination_id/$student_id/publish" "journey-publish-$run_id" '{}'
  result_id="$(json_field "$result_response" resultId)"
  domain_request "$transcript_response" 200 8085 POST "/api/v1/assessment/transcripts/$institution/$student_id" "journey-transcript-$run_id" '{}'
  transcript_id="$(json_field "$transcript_response" transcriptId)"

  require_uuid_values "$cycle_id" "$application_id" "$student_id" "$offering_id" "$registration_id" \
    "$session_id" "$attendance_id" "$term_id" "$demand_id" "$payment_id" "$examination_id" "$mark_id" "$result_id" "$transcript_id"
  require_database_checks admissions_student <<SQL
select name from (values
  ('accepted application', (select count(*) = 1 and bool_and(application_id = '$application_id' and state = 'ACCEPTED')
    from applications where institution_id = '$institution' and cycle_id = '$cycle_id')),
  ('student', (select count(*) = 1 and bool_and(student_id = '$student_id')
    from students where institution_id = '$institution' and source_application_id = '$application_id')),
  ('enrolment', (select count(*) = 1 and bool_and(student_id = '$student_id' and status = 'ENROLLED')
    from enrolments where institution_id = '$institution' and application_id = '$application_id')),
  ('correlated enrolment audit', (select count(*) = 1 and bool_and(correlation_id = '$correlation_id' and outcome = 'SUCCESS')
    from audit_records where institution_id = '$institution' and action = 'admissions.enrol' and target_id = '$student_id')),
  ('enrolment event context', (select count(*) = 1 and bool_and(correlation_id = '$correlation_id' and traceparent = '$traceparent')
    from outbox_events where topic = 'student.enrolled.v1' and event_key = '$student_id'))
) as checks(name, passed) where passed is not true;
SQL
  require_database_checks academics_attendance <<SQL
select name from (values
  ('active registration', (select count(*) = 1 and bool_and(registration_id = '$registration_id' and state = 'ACTIVE')
    from registrations where institution_id = '$institution' and offering_id = '$offering_id' and student_id = '$student_id')),
  ('attendance mark', (select count(*) = 1 and bool_and(mark_id = '$attendance_id' and status = 'PRESENT' and version = 1)
    from attendance_marks where institution_id = '$institution' and session_id = '$session_id' and student_id = '$student_id')),
  ('correlated registration audit', (select count(*) = 1 and bool_and(correlation_id = '$correlation_id' and outcome = 'SUCCESS')
    from academic_audit where institution_id = '$institution' and operation = 'academic.registration.create' and target_id = '$registration_id')),
  ('correlated attendance audit', (select count(*) = 1 and bool_and(correlation_id = '$correlation_id' and outcome = 'SUCCESS')
    from academic_audit where institution_id = '$institution' and operation = 'attendance.mark' and target_id = '$attendance_id'))
) as checks(name, passed) where passed is not true;
SQL
  require_database_checks finance <<SQL
select name from (values
  ('settled fee demand', (select count(*) = 1 and bool_and(demand_id = '$demand_id' and status = 'PAID' and outstanding = 0)
    from demands where institution_id = '$institution' and academic_term_id = '$term_id' and student_id = '$student_id')),
  ('succeeded local payment', (select count(*) = 1 and bool_and(payment_id = '$payment_id' and status = 'SUCCEEDED' and amount = 1000)
    from payments where institution_id = '$institution' and demand_id = '$demand_id')),
  ('fee demand audit', (select count(*) = 1 and bool_and(outcome = 'SUCCESS')
    from finance_audit where institution_id = '$institution' and action = 'DEMAND_CREATED' and demand_id = '$demand_id')),
  ('payment audit', (select count(*) = 1 and bool_and(outcome = 'SUCCESS' and reason = '$reason')
    from finance_audit where institution_id = '$institution' and action = 'PAYMENT_SUCCEEDED' and demand_id = '$demand_id'))
) as checks(name, passed) where passed is not true;
SQL
  require_database_checks assessment_result <<SQL
select name from (values
  ('approved assessment mark', (select count(*) = 1 and bool_and(mark_id = '$mark_id' and state = 'APPROVED' and mark = 85)
    from marks where institution_id = '$institution' and examination_id = '$examination_id' and student_id = '$student_id')),
  ('published result version', (select count(*) = 1 and bool_and(result_id = '$result_id' and state = 'PUBLISHED' and version = 1 and mark = 85)
    from result_versions where institution_id = '$institution' and examination_id = '$examination_id' and student_id = '$student_id')),
  ('unexpired transcript', (select count(*) = 1 and bool_and(transcript_id = '$transcript_id' and result_version_id = '$result_id' and expires_at > now())
    from transcript_documents where institution_id = '$institution' and student_id = '$student_id')),
  ('result publication audit', (select count(*) = 1 from assessment_audit
    where institution_id = '$institution' and operation = 'assessment.result.publish' and target_id = '$result_id')),
  ('transcript generation audit', (select count(*) = 1 from assessment_audit
    where institution_id = '$institution' and operation = 'assessment.transcript.generate' and target_id = '$transcript_id')),
  ('result event context', (select count(*) = 1 and bool_and(payload->>'correlationId' = '$correlation_id' and payload->>'traceparent' = '$traceparent')
    from assessment_outbox where institution_id = '$institution' and event_type = 'assessment.result.published' and aggregate_id = '$result_id')),
  ('transcript event context', (select count(*) = 1 and bool_and(payload->>'correlationId' = '$correlation_id' and payload->>'traceparent' = '$traceparent')
    from assessment_outbox where institution_id = '$institution' and event_type = 'assessment.transcript.generated' and aggregate_id = '$transcript_id'))
) as checks(name, passed) where passed is not true;
SQL
  assert_lifecycle_kpi "$institution" student.application.submitted application-conversion admissions_student outbox_events "$application_id"
  assert_lifecycle_kpi "$institution" student.enrolled enrolment-total admissions_student outbox_events "$student_id"
  assert_lifecycle_kpi "$institution" assessment.result.published results-published assessment_result assessment_outbox "$result_id" true
  echo "lifecycle KPI checks passed through authenticated analytics HTTP ingress"

  local duplicate_enrolment_response duplicate_attendance_response restart_before restart_after
  duplicate_enrolment_response="$work_dir/journey-enrolment-duplicate.json"
  domain_request "$duplicate_enrolment_response" 201 8082 POST /api/v1/enrolments "journey-enrolment-$run_id" \
    "{\"applicationId\":\"$application_id\",\"institutionId\":\"$institution\",\"operatingInstitutionId\":\"$institution\",\"awardingInstitutionId\":\"$institution\"}"
  [[ "$(json_field "$duplicate_enrolment_response" studentId)" == "$student_id" ]] || {
    echo "duplicate enrolment changed the student identity" >&2
    exit 1
  }
  duplicate_attendance_response="$work_dir/journey-attendance-duplicate.json"
  domain_request "$duplicate_attendance_response" 201 8083 POST /api/v1/academics/attendance/marks "journey-attendance-$run_id" \
    "{\"institutionId\":\"$institution\",\"sessionId\":\"$session_id\",\"studentId\":\"$student_id\",\"status\":\"PRESENT\"}"
  [[ "$(json_field "$duplicate_attendance_response" markId)" == "$attendance_id" ]] || {
    echo "duplicate attendance changed the mark identity" >&2
    exit 1
  }

  restart_before="$work_dir/journey-kpi-restart-before.json"
  restart_after="$work_dir/journey-kpi-restart-after.json"
  domain_request "$restart_before" 200 8089 GET \
    "/api/v1/analytics/kpis/results-published/$institution" "journey-restart-before-$run_id"
  "${compose[@]}" restart analytics-service >/dev/null
  for _ in $(seq 1 30); do
    restart_row="$("${compose[@]}" --profile app ps --all --format '{{.Service}}|{{.State}}|{{.Health}}|{{.ExitCode}}' analytics-service)"
    if [[ "$restart_row" == "analytics-service|running|healthy|0" ]] && \
      curl -fsS --noproxy 127.0.0.1 http://127.0.0.1:8089/api/v1/health >/dev/null; then
      break
    fi
    sleep 1
  done
  [[ "$restart_row" == "analytics-service|running|healthy|0" ]] || {
    echo "analytics service did not recover after restart: $restart_row" >&2
    exit 1
  }
  domain_request "$restart_after" 200 8089 GET \
    "/api/v1/analytics/kpis/results-published/$institution" "journey-restart-after-$run_id"
  python3 - "$restart_before" "$restart_after" <<'PY'
import json
import sys
from pathlib import Path

before = json.loads(Path(sys.argv[1]).read_text(encoding="utf-8"))
after = json.loads(Path(sys.argv[2]).read_text(encoding="utf-8"))
if before["value"] != after["value"] or before["lastEventId"] != after["lastEventId"]:
    raise SystemExit("analytics restart replay changed the KPI business state")
if after["freshness"] != "FRESH":
    raise SystemExit("analytics projection was not fresh after consumer restart")
PY
  echo "duplicate command and analytics consumer restart recovery passed"
  echo "full authenticated domain lifecycle passed: student=$student_id result=$result_id transcript=$transcript_id"
}

health_response="$work_dir/health.json"
health_status="$(request_status "$health_response" "$gateway_url/api/v1/health")"
require_status 200 "$health_status" "$health_response"
[[ "$(json_field "$health_response" status)" == "UP" ]]

invalid_response="$work_dir/invalid.json"
invalid_status="$(request_status "$invalid_response" -H 'Authorization: Bearer not.a.jwt' "$gateway_url/api/v1/topology/institutions")"
require_status 401 "$invalid_status" "$invalid_response"
[[ "$(json_field "$invalid_response" errorName)" == INVALID_TOKEN ]]

missing_reason_response="$work_dir/missing-reason.json"
missing_reason_status="$(request_status "$missing_reason_response" "${common_headers[@]}" "$gateway_url/api/v1/topology/institutions")"
require_status 422 "$missing_reason_status" "$missing_reason_response"
[[ "$(json_field "$missing_reason_response" errorName)" == ACCESS_REASON_REQUIRED ]]

assert_full_domain_journey

create_institution() {
  local key="$1"
  local name="$2"
  local output="$3"
  request_status "$output" \
    "${common_headers[@]}" \
    -H "Idempotency-Key: $key" \
    -H 'Content-Type: application/json' \
    -H 'X-Access-Reason: compose synthetic topology setup' \
    -X POST "$gateway_url/api/v1/topology/institutions" \
    --data "{\"name\":\"$name\",\"type\":\"UNIVERSITY\",\"reason\":\"compose synthetic topology setup\",\"mfaAssurance\":\"MFA_RECENT\"}"
}

institution_response="$work_dir/institution.json"
institution_key="compose-institution-$run_id"
institution_status="$(create_institution "$institution_key" "Compose University $run_id" "$institution_response")"
require_status 201 "$institution_status" "$institution_response"
institution_id="$(json_field "$institution_response" institutionId)"
require_uuid_values "$institution_id"

duplicate_response="$work_dir/institution-duplicate.json"
duplicate_status="$(create_institution "$institution_key" "Compose University $run_id" "$duplicate_response")"
require_status 201 "$duplicate_status" "$duplicate_response"
[[ "$(json_field "$duplicate_response" institutionId)" == "$institution_id" ]]

idempotency_count="$(db_query "select count(*) from idempotency_records where idempotency_key = '$institution_key'")"
[[ "$idempotency_count" == 1 ]] || {
  echo "expected exactly one idempotency record, received $idempotency_count" >&2
  exit 1
}

institution_outbox_count="$(db_query "select count(*) from outbox_events where topic = 'topology.institution.v1' and event_key = '$institution_id'")"
[[ "$institution_outbox_count" == 1 ]] || {
  echo "expected exactly one institution outbox row, received $institution_outbox_count" >&2
  exit 1
}

audit_count="$(db_query "select count(*) from audit_records where action = 'topology.institution.create' and target_id = '$institution_id' and correlation_id = '$correlation_id' and traceparent = '$traceparent'")"
[[ "$audit_count" == 1 ]] || {
  echo "expected exactly one audit row with the requested correlation and trace context, received $audit_count" >&2
  exit 1
}

campus_response="$work_dir/campus.json"
campus_key="compose-campus-$run_id"
campus_status="$(request_status "$campus_response" \
  "${common_headers[@]}" \
  -H "Idempotency-Key: $campus_key" \
  -H 'Content-Type: application/json' \
  -X POST "$gateway_url/api/v1/topology/campuses" \
  --data "{\"institutionId\":\"$institution_id\",\"name\":\"Main Campus $run_id\",\"reason\":\"compose synthetic topology setup\",\"mfaAssurance\":\"MFA_RECENT\"}")"
require_status 201 "$campus_status" "$campus_response"
campus_id="$(json_field "$campus_response" campusId)"
require_uuid_values "$campus_id"

campus_page="$work_dir/campuses.json"
campus_page_status="$(request_status "$campus_page" \
  "${common_headers[@]}" \
  -H 'X-Access-Reason: compose synthetic topology read' \
  "$gateway_url/api/v1/topology/campuses?institutionId=$institution_id&limit=25")"
require_status 200 "$campus_page_status" "$campus_page"
python3 - "$campus_page" "$campus_id" <<'PY'
import json
import sys

with open(sys.argv[1], encoding="utf-8") as source:
    items = json.load(source)["items"]
assert any(item["campusId"] == sys.argv[2] for item in items)
PY

published_count=0
for _ in $(seq 1 15); do
  published_count="$(db_query "select count(*) from outbox_events where topic = 'topology.campus.v1' and event_key = '$campus_id' and published_at is not null")"
  [[ "$published_count" == 1 ]] && break
  sleep 1
done
[[ "$published_count" == 1 ]] || {
  echo "expected exactly one published campus outbox row, received $published_count" >&2
  exit 1
}

campus_events="$work_dir/campus-events.jsonl"
"${compose[@]}" exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server kafka:9092 --topic topology.campus.v1 --from-beginning --timeout-ms 5000 \
  >"$campus_events" 2>/dev/null || true
python3 - "$campus_events" "$campus_id" "$correlation_id" "$traceparent" <<'PY'
import json
import sys

event_file, campus_id, correlation_id, traceparent = sys.argv[1:]
for line in open(event_file, encoding="utf-8"):
    try:
        event = json.loads(line)
    except json.JSONDecodeError:
        continue
    if event.get("aggregateId") != campus_id:
        continue
    assert event.get("correlationId") == correlation_id
    assert event.get("traceparent") == traceparent
    assert event.get("data", {}).get("campusId") == campus_id
    break
else:
    raise SystemExit("campus event was not observed on Kafka")
PY

echo "authenticated topology E2E passed: institution=$institution_id campus=$campus_id"
