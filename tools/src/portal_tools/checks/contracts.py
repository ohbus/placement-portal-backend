"""Internal helper for ``make contracts``: check syntax, refs, and synthetic fixtures."""

from __future__ import annotations

import json
import re
import sys
from copy import deepcopy
from datetime import datetime
from pathlib import Path
from typing import Any
from urllib.parse import urlparse

from portal_tools.checks._common import load_json_strict, load_yaml_strict

UUID = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
FORBIDDEN = re.compile(
    r"(email|phone|aadhaar|apaar|roll[-_ ]?number|document[-_ ]?content|"
    r"password|secret|token|raw[-_ ]?personal)",
    re.IGNORECASE,
)


class ContractValidationError(ValueError):
    pass


def resolve_ref(ref: str, source_path: Path, root_document: dict) -> tuple[dict, Path, dict]:
    target, _, fragment = ref.partition("#")
    if target:
        resolved_path = (source_path.parent / target).resolve()
        document = (
            load_json_strict(resolved_path)
            if resolved_path.suffix == ".json"
            else load_yaml_strict(resolved_path)
        )
    else:
        resolved_path = source_path
        document = root_document
    schema = document
    if fragment:
        for segment in fragment.removeprefix("/").split("/"):
            schema = schema[segment.replace("~1", "/").replace("~0", "~")]
    return schema, resolved_path, document


def validate_instance(
    instance: Any,
    schema: dict,
    source_path: Path,
    root_document: dict,
    location: str = "$",
) -> None:
    if "$ref" in schema:
        target, target_path, target_document = resolve_ref(
            schema["$ref"], source_path, root_document
        )
        validate_instance(instance, target, target_path, target_document, location)
        return
    for member in schema.get("allOf", []):
        validate_instance(instance, member, source_path, root_document, location)
    if "oneOf" in schema:
        matches = 0
        for member in schema["oneOf"]:
            try:
                validate_instance(instance, member, source_path, root_document, location)
                matches += 1
            except ContractValidationError:
                pass
        if matches != 1:
            raise ContractValidationError(
                f"{location}: expected exactly one matching schema, got {matches}"
            )
    if "not" in schema:
        try:
            validate_instance(instance, schema["not"], source_path, root_document, location)
        except ContractValidationError:
            pass
        else:
            raise ContractValidationError(f"{location}: matched a forbidden schema")
    if "if" in schema:
        try:
            validate_instance(instance, schema["if"], source_path, root_document, location)
        except ContractValidationError:
            conditional = schema.get("else")
        else:
            conditional = schema.get("then")
        if conditional:
            validate_instance(instance, conditional, source_path, root_document, location)

    expected_type = schema.get("type")
    if isinstance(expected_type, list):
        if instance is None and "null" in expected_type:
            return
        expected_type = next((value for value in expected_type if value != "null"), None)
    type_matches = {
        "object": lambda value: isinstance(value, dict),
        "array": lambda value: isinstance(value, list),
        "string": lambda value: isinstance(value, str),
        "integer": lambda value: isinstance(value, int) and not isinstance(value, bool),
        "boolean": lambda value: isinstance(value, bool),
        "null": lambda value: value is None,
    }
    if expected_type and (
        expected_type not in type_matches or not type_matches[expected_type](instance)
    ):
        raise ContractValidationError(f"{location}: expected {expected_type}")
    if "const" in schema and instance != schema["const"]:
        raise ContractValidationError(f"{location}: expected constant {schema['const']!r}")
    if "enum" in schema and instance not in schema["enum"]:
        raise ContractValidationError(f"{location}: value is outside the enum")

    if isinstance(instance, dict):
        missing = set(schema.get("required", [])) - set(instance)
        if missing:
            raise ContractValidationError(f"{location}: missing required fields {sorted(missing)}")
        properties = schema.get("properties", {})
        if schema.get("additionalProperties") is False:
            extra = set(instance) - set(properties)
            if extra:
                raise ContractValidationError(f"{location}: unexpected fields {sorted(extra)}")
        for name, value in instance.items():
            if name in properties:
                validate_instance(
                    value, properties[name], source_path, root_document, f"{location}.{name}"
                )
    elif isinstance(instance, list):
        if len(instance) < schema.get("minItems", 0) or len(instance) > schema.get(
            "maxItems", len(instance)
        ):
            raise ContractValidationError(f"{location}: array length is outside bounds")
        if (
            schema.get("uniqueItems")
            and len({json.dumps(value, sort_keys=True) for value in instance}) != len(instance)
        ):
            raise ContractValidationError(f"{location}: array items are not unique")
        if "items" in schema:
            for index, value in enumerate(instance):
                validate_instance(
                    value, schema["items"], source_path, root_document, f"{location}[{index}]"
                )
    elif isinstance(instance, str):
        if len(instance) < schema.get("minLength", 0) or len(instance) > schema.get(
            "maxLength", len(instance)
        ):
            raise ContractValidationError(f"{location}: string length is outside bounds")
        if schema.get("pattern") and not re.fullmatch(schema["pattern"], instance):
            raise ContractValidationError(f"{location}: string does not match pattern")
        if schema.get("format") == "uuid" and not UUID.fullmatch(instance):
            raise ContractValidationError(f"{location}: invalid UUID")
        if schema.get("format") == "date-time":
            try:
                parsed = datetime.fromisoformat(instance)
            except ValueError as exc:
                raise ContractValidationError(f"{location}: invalid date-time") from exc
            if parsed.tzinfo is None:
                raise ContractValidationError(f"{location}: date-time must include an offset")
        if schema.get("format") == "uri" and not urlparse(instance).scheme:
            raise ContractValidationError(f"{location}: invalid URI")


def walk_refs(value: Any):
    if isinstance(value, dict):
        if isinstance(value.get("$ref"), str):
            yield value["$ref"]
        for child in value.values():
            yield from walk_refs(child)
    elif isinstance(value, list):
        for child in value:
            yield from walk_refs(child)


def check_refs(root: Path) -> None:
    for path in root.rglob("*.json"):
        document = load_json_strict(path)
        for ref in walk_refs(document):
            target = ref.split("#", 1)[0]
            if target and not (path.parent / target).resolve().is_file():
                raise SystemExit(f"missing external reference: {path}: {ref}")
    for path in root.rglob("*.yaml"):
        for ref in re.findall(r"\$ref:\s*['\"]?([^'\"\s]+)", path.read_text(encoding="utf-8")):
            target = ref.split("#", 1)[0]
            if target and not (path.parent / target).resolve().is_file():
                raise SystemExit(f"missing external reference: {path}: {ref}")


def check_schema(path: Path) -> None:
    document = load_json_strict(path)
    required = document.get("required", [])
    if not document.get("$schema") or not document.get("$id") or document.get("type") != "object":
        raise SystemExit(f"schema metadata is incomplete: {path}")
    if not required:
        raise SystemExit(f"schema has no required contract fields: {path}")
    properties = document.get("properties", {})
    missing = set(required) - set(properties)
    if missing:
        raise SystemExit(f"schema required fields are not declared: {path}: {sorted(missing)}")


def check_fixture(path: Path) -> None:
    document = load_json_strict(path)
    if document.get("synthetic") is not True:
        raise SystemExit(f"fixture is not explicitly synthetic: {path}")
    encoded = json.dumps(document)
    if FORBIDDEN.search(encoded):
        raise SystemExit(f"fixture contains prohibited personal data or credentials: {path}")
    if "expected" not in document:
        raise SystemExit(f"fixture has no expected assertions: {path}")
    if path.name == "mvp-acceptance.json":
        required = {
            "standaloneUniversity",
            "affiliatedNetwork",
            "security",
            "idempotency",
            "recovery",
            "publishedResult",
        }
        if not required.issubset(document):
            raise SystemExit(f"MVP fixture is incomplete: {sorted(required - set(document))}")
    if path.name == "duplicate-delivery.json":
        event = document["event"]
        if not UUID.match(event["eventId"]) or not UUID.match(event["aggregateId"]):
            raise SystemExit(f"duplicate fixture has invalid event identity: {path}")
    if path.name == "topology-events.json":
        check_topology_events(document, path)
    if path.name == "admissions-events.json":
        check_admissions_events(document, path)
    if path.name == "executable-operations.json":
        check_executable_operations(document, path)
    if path.name == "admissions-document-examples.json":
        check_admissions_document_examples(document, path)
    if path.name == "finance-examples.json":
        check_finance_examples(document, path)


def check_topology_events(document: dict, path: Path) -> None:
    expected_schema = "https://contracts.placementportal.local/json-schema/v1/topology-event.schema.json"
    required = {
        "specversion",
        "id",
        "type",
        "source",
        "time",
        "subject",
        "schemaVersion",
        "aggregateId",
        "institutionId",
        "actorId",
        "correlationId",
        "causationId",
        "datacontenttype",
        "dataschema",
        "data",
    }
    typed_fields = {
        "topology.institution.created": {
            "institutionId",
            "name",
            "type",
            "awardingInstitutionId",
            "active",
        },
        "topology.campus.created": {"campusId", "institutionId", "name", "active"},
        "topology.department.created": {
            "departmentId",
            "institutionId",
            "campusId",
            "name",
            "active",
        },
        "topology.relationship.created": {
            "relationshipId",
            "institutionId",
            "relatedInstitutionId",
            "relationshipType",
            "active",
        },
    }
    events = document.get("events", [])
    if len(events) != document.get("expected", {}).get("typedEvents") or len(events) != len(
        typed_fields
    ):
        raise SystemExit(f"topology event fixture count is incomplete: {path}")
    for event in events:
        if (
            set(event) != required
            or event["specversion"] != "1.0"
            or event["schemaVersion"] != "v1"
        ):
            raise SystemExit(f"topology event envelope is incomplete: {path}")
        if not UUID.match(event["id"]) or not UUID.match(event["aggregateId"]):
            raise SystemExit(f"topology event identity is invalid: {path}")
        if event["datacontenttype"] != "application/json" or event["dataschema"] != expected_schema:
            raise SystemExit(f"topology event schema metadata is invalid: {path}")
        event_type = event["type"]
        if event_type not in typed_fields or set(event["data"]) != typed_fields[event_type]:
            raise SystemExit(f"topology event data is not typed: {path}: {event_type}")


def check_admissions_events(document: dict, path: Path) -> None:
    required_envelope = {
        "specversion",
        "id",
        "type",
        "source",
        "time",
        "subject",
        "schemaVersion",
        "aggregateId",
        "institutionId",
        "actorId",
        "correlationId",
        "causationId",
        "datacontenttype",
        "dataschema",
        "privacy",
        "data",
    }
    typed_fields = {
        "student.application.submitted": {
            "applicationId",
            "institutionId",
            "cycleId",
            "programmeId",
        },
        "student.enrolled": {
            "studentId",
            "institutionId",
            "applicationId",
            "enrolmentId",
            "linkageId",
            "operatingInstitutionId",
            "awardingInstitutionId",
        },
    }
    expected_schemas = {
        event_type: f"https://contracts.placementportal.local/json-schema/v1/{name}-event.schema.json"
        for event_type, name in (
            ("student.application.submitted", "application-submitted"),
            ("student.enrolled", "student-enrolled"),
        )
    }
    events = document.get("events", [])
    if len(events) != len(typed_fields) or document.get("expected", {}).get("typedEvents") != len(
        events
    ):
        raise SystemExit(f"admissions event fixture count is incomplete: {path}")
    for event in events:
        event_type = event.get("type")
        if (
            set(event) != required_envelope
            or event.get("specversion") != "1.0"
            or event.get("datacontenttype") != "application/json"
        ):
            raise SystemExit(f"admissions event envelope is incomplete: {path}: {event_type}")
        for field in ("id", "aggregateId", "institutionId", "correlationId", "causationId"):
            if not UUID.match(event.get(field, "")):
                raise SystemExit(
                    f"admissions event identity is invalid: {path}: {event_type}: {field}"
                )
        if event_type not in typed_fields or set(event.get("data", {})) != typed_fields[event_type]:
            raise SystemExit(f"admissions event data is not typed: {path}: {event_type}")
        if (
            event.get("dataschema") != expected_schemas[event_type]
            or event.get("schemaVersion") != "v1"
        ):
            raise SystemExit(f"admissions event schema metadata is invalid: {path}: {event_type}")
        if event.get("institutionId") != event["data"]["institutionId"]:
            raise SystemExit(f"admissions event crosses institution scope: {path}: {event_type}")
        privacy = event.get("privacy", {})
        if privacy.get("institutionId") != event.get("institutionId") or not privacy.get(
            "dataSubjectRef"
        ):
            raise SystemExit(
                f"admissions event privacy envelope is incomplete: {path}: {event_type}"
            )


def check_executable_operations(document: dict, path: Path) -> None:
    commands = document.get("commands", {})
    required_commands = {
        "admissionCycle",
        "application",
        "transition",
        "enrolment",
        "privacyVerification",
        "privacyAccess",
        "privacyPortability",
        "privacyRectification",
        "privacyRestriction",
        "privacyObjection",
        "privacyErasure",
        "consentWithdrawal",
        "privacyApproval",
        "privacyExport",
        "privacyPolicy",
        "privacyDataInventory",
        "privacyConsentRecord",
        "replay",
    }
    if set(commands) != required_commands:
        raise SystemExit(f"executable operation fixture is incomplete: {path}")
    institution_id = commands["application"].get("institutionId")
    if not UUID.match(institution_id or ""):
        raise SystemExit(f"executable operation fixture has invalid institution scope: {path}")
    if any(command.get("institutionId") != institution_id for command in commands.values()):
        raise SystemExit(f"executable operation fixture has inconsistent institution scope: {path}")
    replay = commands["replay"]
    if replay.get("scope") != "INSTITUTION" or replay.get("institutionId") != institution_id:
        raise SystemExit(f"replay fixture is missing institution scope: {path}")
    responses = document.get("responses", {})
    if set(responses) != {
        "application",
        "enrolment",
        "privacyRequest",
        "privacyVerification",
        "replay",
    }:
        raise SystemExit(f"executable response fixture is incomplete: {path}")
    for response in responses.values():
        if response.get("institutionId", institution_id) != institution_id:
            raise SystemExit(f"executable response fixture crosses institution scope: {path}")
    if (
        responses["application"].get("state") != "SUBMITTED"
        or responses["enrolment"].get("status") != "ENROLLED"
    ):
        raise SystemExit(f"admissions success response fixture is invalid: {path}")
    if (
        responses["privacyRequest"].get("status") != "PENDING_APPROVAL"
        or responses["replay"].get("status") != "ACCEPTED"
    ):
        raise SystemExit(f"privacy or replay response fixture is invalid: {path}")
    if responses["privacyVerification"].get("status") != "VERIFIED":
        raise SystemExit(f"privacy verification response fixture is invalid: {path}")
    expected = document.get("expected", {})
    required = {
        "admissionsExecutable",
        "privacyExecutable",
        "replayExecutable",
        "institutionScoped",
        "idempotencyRequired",
        "auditRequired",
    }
    if set(expected) != required or not all(expected.values()):
        raise SystemExit(f"executable operation assertions are incomplete: {path}")


def check_admissions_document_examples(document: dict, path: Path) -> None:
    if set(document) != {
        "fixture",
        "synthetic",
        "restExamples",
        "stateTransitions",
        "documentLifecycle",
        "expected",
    }:
        raise SystemExit(f"admissions/document examples fixture shape is incomplete: {path}")
    expected_operations = {
        "createAdmissionCycle",
        "submitApplication",
        "transitionApplication",
        "enrolAcceptedApplication",
    }
    examples = document["restExamples"]
    if {example.get("operationId") for example in examples} != expected_operations:
        raise SystemExit(f"admissions REST examples are incomplete: {path}")
    if document["stateTransitions"] != [
        "SUBMITTED",
        "UNDER_REVIEW",
        "NEEDS_INFORMATION",
        "OFFERED",
        "ACCEPTED",
        "WITHDRAWN",
    ]:
        raise SystemExit(f"admissions state transition documentation is incomplete: {path}")
    if document["documentLifecycle"] != ["PENDING_SCAN", "AVAILABLE", "QUARANTINED"]:
        raise SystemExit(f"document lifecycle documentation is incomplete: {path}")
    if set(document["expected"]) != {
        "restExamplesValidate",
        "eventsValidate",
        "idempotencyDocumented",
    } or not all(document["expected"].values()):
        raise SystemExit(f"admissions/document example assertions are incomplete: {path}")


def check_finance_examples(document: dict, path: Path) -> None:
    required_commands = {
        "feeStructure",
        "demand",
        "instalment",
        "pendingPayment",
        "reconciledCallback",
        "manualReceipt",
    }
    if set(document) != {"fixture", "synthetic", "commands", "states", "expected"}:
        raise SystemExit(f"finance example fixture shape is incomplete: {path}")
    if set(document["commands"]) != required_commands:
        raise SystemExit(f"finance command examples are incomplete: {path}")
    institution = document["commands"]["demand"].get("institutionId")
    if not UUID.fullmatch(institution or ""):
        raise SystemExit(f"finance examples have invalid institution scope: {path}")
    for command in document["commands"].values():
        if command.get("institutionId") != institution:
            raise SystemExit(f"finance examples cross institution scope: {path}")
    if document["commands"]["pendingPayment"].get("outcome") != "PENDING":
        raise SystemExit(f"finance pending example is invalid: {path}")
    callback = document["commands"]["reconciledCallback"]
    pending = document["commands"]["pendingPayment"]
    if (
        callback.get("outcome") != "RECONCILED"
        or callback.get("providerReference") != pending.get("providerReference")
    ):
        raise SystemExit(f"finance reconciliation example is invalid: {path}")
    if document["commands"]["manualReceipt"].get("amount") != callback.get("amount"):
        raise SystemExit(f"finance receipt example is invalid: {path}")
    expected = document["expected"]
    required = {
        "stateTransitionsDocumented",
        "manualReceiptUsesLocalAdapter",
        "failedPaymentLeavesBalanceOutstanding",
        "duplicateIntentIsIdempotent",
        "conflictingProviderReferenceIsQuarantined",
        "boundedOutboxRetry",
        "institutionScoped",
    }
    if set(expected) != required or not all(expected.values()):
        raise SystemExit(f"finance example assertions are incomplete: {path}")


def require_executable_contracts(
    openapi: dict,
    asyncapi: dict,
    ownership: dict,
    authorization: dict,
) -> None:
    operation_ids = {
        "createAdmissionCycle",
        "submitApplication",
        "getApplication",
        "transitionApplication",
        "enrolAcceptedApplication",
        "getPrivacyRequestStatus",
        "verifyPrivacySubject",
        "requestPrivacyAccess",
        "requestPrivacyPortability",
        "requestPrivacyRectification",
        "requestPrivacyRestriction",
        "requestPrivacyObjection",
        "requestPrivacyErasure",
        "downloadPrivacyArtifact",
        "withdrawPrivacyConsent",
        "approvePrivacyRequest",
        "rejectPrivacyRequest",
        "createPrivacyExport",
        "recordPrivacyNotice",
        "recordPrivacyPolicy",
        "recordRetentionPolicy",
        "recordPrivacyHold",
        "recordPrivacyTransfer",
        "recordProcessingActivity",
        "recordPrivacyDpia",
        "recordPrivacyBreach",
        "recordPrivacyDataInventory",
        "recordPrivacyConsent",
        "replayDeadLetter",
    }
    operation_entries = [
        (operation["operationId"], path, method, operation)
        for path, path_item in openapi.get("paths", {}).items()
        for method, operation in path_item.items()
        if method in {"get", "post", "put", "patch", "delete"}
    ]
    if len(operation_entries) != len({entry[0] for entry in operation_entries}):
        raise SystemExit("OpenAPI operation identifiers are not unique")
    operations = {
        operation_id: (path, method, operation)
        for operation_id, path, method, operation in operation_entries
    }
    missing = operation_ids - set(operations)
    if missing:
        raise SystemExit(f"executable OpenAPI operations are missing: {sorted(missing)}")
    admission_ids = {
        "createAdmissionCycle",
        "submitApplication",
        "getApplication",
        "transitionApplication",
        "enrolAcceptedApplication",
    }
    for operation_id in admission_ids:
        operation = operations[operation_id][2]
        parameter_refs = {
            item.get("$ref", "").split("/")[-1] for item in operation.get("parameters", [])
        }
        if "ConditionalAccessReason" not in parameter_refs or "500" not in operation.get(
            "responses", {}
        ):
            raise SystemExit(
                f"admissions operation lacks conditional provider reason or governed 500 response: "
                f"{operation_id}"
            )
    privileged_ids = (
        operation_ids
        - admission_ids
        - {
            "verifyPrivacySubject",
            "requestPrivacyAccess",
            "requestPrivacyPortability",
            "requestPrivacyRectification",
            "requestPrivacyRestriction",
            "requestPrivacyObjection",
            "requestPrivacyErasure",
            "getPrivacyRequestStatus",
            "downloadPrivacyArtifact",
            "withdrawPrivacyConsent",
        }
    )
    for operation_id in privileged_ids:
        parameter_refs = {
            item.get("$ref", "").split("/")[-1]
            for item in operations[operation_id][2].get("parameters", [])
        }
        if "AccessReason" not in parameter_refs:
            raise SystemExit(f"privileged operation lacks X-Access-Reason: {operation_id}")
    asyncapi_encoded = json.dumps(asyncapi, default=str)
    for schema in ("application-submitted-event.schema.json", "student-enrolled-event.schema.json"):
        if schema not in asyncapi_encoded:
            raise SystemExit(f"AsyncAPI typed admissions payload is missing: {schema}")
    executable_ids = {
        "admissions.create-cycle",
        "admissions.submit-application",
        "admissions.transition-application",
        "admissions.enrol",
        "privacy.get-request-status",
        "privacy.download-artifact",
        "privacy.verify-subject",
        "privacy.request-access",
        "privacy.request-portability",
        "privacy.request-rectification",
        "privacy.request-restriction",
        "privacy.request-objection",
        "privacy.request-erasure",
        "privacy.withdraw-consent",
        "privacy.approve-request",
        "privacy.reject-request",
        "privacy.create-export",
        "privacy.record-notice",
        "privacy.record-policy",
        "privacy.record-retention-policy",
        "privacy.record-hold",
        "privacy.record-transfer",
        "privacy.record-processing-activity",
        "privacy.record-dpia",
        "privacy.record-breach",
        "privacy.record-data-inventory",
        "privacy.record-consent",
        "reliability.replay-dlq",
        "finance.set-student-eligibility",
    }
    command_by_id = {command["id"]: command for command in ownership.get("commands", [])}
    for command_id in executable_ids:
        command = command_by_id.get(command_id, {})
        if not command or command.get("status") == "FUTURE" or command.get("contractOnly") is True:
            raise SystemExit(f"command is not executable in ownership metadata: {command_id}")
        relative_path = command["path"].removeprefix("/api/v1")
        if command["method"].lower() not in openapi.get("paths", {}).get(relative_path, {}):
            raise SystemExit(f"owned command path is absent from OpenAPI: {command_id}")
    self_service_ids = {
        "privacy.get-request-status",
        "privacy.download-artifact",
        "privacy.verify-subject",
        "privacy.request-access",
        "privacy.request-portability",
        "privacy.request-rectification",
        "privacy.request-restriction",
        "privacy.request-objection",
        "privacy.request-erasure",
        "privacy.withdraw-consent",
    }
    for command_id in (
        executable_ids
        - self_service_ids
        - {value for value in executable_ids if value.startswith("admissions.")}
    ):
        require_privileged_ownership(command_by_id[command_id], command_id)
    for command_id in self_service_ids:
        command = command_by_id[command_id]
        idempotency_declared = (
            "idempotencyNamespace" in command or command.get("idempotency") == "not-applicable-read"
        )
        verification_declared = (
            command_id == "privacy.verify-subject"
            or command.get("subjectVerification") == "required"
        )
        if (
            command.get("institutionScope") != "required"
            or command.get("audit") != "required"
            or not idempotency_declared
            or not verification_declared
        ):
            raise SystemExit(f"privacy self-service metadata is incomplete: {command_id}")
    for command_id in {value for value in executable_ids if value.startswith("admissions.")}:
        command = command_by_id[command_id]
        if (
            command.get("providerSuperAdminAccessReason") != "required"
            or command.get("providerSuperAdminMfa") != "token-provenance-required"
        ):
            raise SystemExit(f"admissions provider controls are incomplete: {command_id}")
    rules = authorization.get("rules", {})
    for rule in ("admissionsLifecycle", "enrolment", "privacyAdministration", "dlqReplay"):
        if "mfa" not in rules.get(rule, {}).get("platform-super-admin", ""):
            raise SystemExit(f"authorization matrix lacks token MFA policy: {rule}")
    replay_schema = openapi["components"]["schemas"]["ReplayCommand"]
    if {"reason", "mfaAssurance"} & set(replay_schema.get("properties", {})):
        raise SystemExit("replay must take reason from X-Access-Reason and MFA from token provenance")


def require_privileged_ownership(command: dict, command_id: str) -> None:
    if (
        command.get("mfa") != "token-provenance-required"
        or command.get("accessReasonHeader") != "required"
        or command.get("audit") != "required"
    ):
        raise ContractValidationError(f"privileged ownership metadata is incomplete: {command_id}")


def validate_executable_fixture(root: Path, openapi: dict, fixture: dict) -> None:
    openapi_path = root / "openapi/v1/openapi.yaml"
    command_schemas = {
        "admissionCycle": "AdmissionCycleCommand",
        "application": "ApplicationCommand",
        "transition": "ApplicationTransitionCommand",
        "enrolment": "EnrolmentCommand",
        "privacyVerification": "PrivacyVerificationCommand",
        "privacyAccess": "PrivacyAccessCommand",
        "privacyPortability": "PrivacyPortabilityCommand",
        "privacyRectification": "PrivacyRectificationCommand",
        "privacyRestriction": "PrivacyRestrictionCommand",
        "privacyObjection": "PrivacyObjectionCommand",
        "privacyErasure": "PrivacyErasureCommand",
        "consentWithdrawal": "ConsentWithdrawalCommand",
        "privacyApproval": "PrivacyAdminRequestCommand",
        "privacyExport": "PrivacyExportCommand",
        "privacyDataInventory": "PrivacyDataInventoryCommand",
        "privacyConsentRecord": "PrivacyConsentRecordCommand",
        "privacyPolicy": "PrivacyPolicyCommand",
        "replay": "ReplayCommand",
    }
    response_schemas = {
        "application": "Application",
        "enrolment": "Enrolment",
        "privacyRequest": "PrivacyRequest",
        "privacyVerification": "PrivacyVerification",
        "replay": "CommandAccepted",
    }
    components = openapi["components"]["schemas"]
    for name, schema_name in command_schemas.items():
        validate_instance(
            fixture["commands"][name],
            components[schema_name],
            openapi_path,
            openapi,
            f"$.commands.{name}",
        )
    for name, schema_name in response_schemas.items():
        validate_instance(
            fixture["responses"][name],
            components[schema_name],
            openapi_path,
            openapi,
            f"$.responses.{name}",
        )


def check_student_enrolled_compatibility(root: Path) -> None:
    path = root / "json-schema/v1/student-enrolled.schema.json"
    schema = load_json_strict(path)
    legacy_required = {"studentId", "institutionId", "applicationId"}
    if set(schema.get("required", [])) != legacy_required:
        raise SystemExit("student.enrolled v1 changed its required-field contract")
    legacy = {
        field: f"00000000-0000-0000-0000-00000000000{index}"
        for index, field in enumerate(sorted(legacy_required), 1)
    }
    validate_instance(legacy, schema, path, schema, "$.studentEnrolledV1Legacy")


def run_negative_self_checks(
    root: Path, openapi: dict, ownership: dict, fixture: dict
) -> None:
    invalid_date = deepcopy(fixture["commands"]["admissionCycle"])
    invalid_date["opensAt"] = "not-a-date"
    try:
        validate_instance(
            invalid_date,
            openapi["components"]["schemas"]["AdmissionCycleCommand"],
            root / "openapi/v1/openapi.yaml",
            openapi,
        )
    except ContractValidationError:
        pass
    else:
        raise SystemExit("contract verifier did not reject an invalid date-time")
    privileged = deepcopy(
        next(command for command in ownership["commands"] if command["id"] == "reliability.replay-dlq")
    )
    privileged.pop("mfa", None)
    try:
        require_privileged_ownership(privileged, privileged["id"])
    except ContractValidationError:
        pass
    else:
        raise SystemExit("contract verifier did not reject missing MFA provenance")
    replay_schema = openapi["components"]["schemas"]["ReplayCommand"]
    for invalid_replay in (
        {"dlqRecordId": fixture["commands"]["replay"]["dlqRecordId"], "scope": "INSTITUTION"},
        {
            "dlqRecordId": fixture["commands"]["replay"]["dlqRecordId"],
            "scope": "GLOBAL_PROVIDER",
            "institutionId": fixture["commands"]["replay"]["institutionId"],
        },
    ):
        try:
            validate_instance(
                invalid_replay, replay_schema, root / "openapi/v1/openapi.yaml", openapi
            )
        except ContractValidationError:
            continue
        raise SystemExit("contract verifier did not enforce conditional replay scope")


def check_admin_client_contract(root: Path, openapi: dict) -> None:
    """Keep the provider UI client aligned with the executable BFF contract."""
    client_path = root.parent / "services/admin-service/frontend/src/control-plane-client.ts"
    generated_path = root.parent / "services/admin-service/frontend/src/generated/admin-api.ts"
    source = client_path.read_text(encoding="utf-8") + "\n" + generated_path.read_text(encoding="utf-8")
    routes = {
        "getProviderServiceHealth": "/api/v1/admin/control-plane/health",
        "getProviderKafkaStatus": "/api/v1/admin/control-plane/kafka",
        "getProviderKpiStatus": "/api/v1/admin/control-plane/kpis",
        "getProviderDashboards": "/api/v1/admin/control-plane/dashboards",
        "getProviderVisibleScope": "/api/v1/admin/control-plane/scope?",
        "searchProviderAudit": "/api/v1/admin/audit?",
        "replayDeadLetter": "/api/v1/admin/reliability/replay",
    }
    operations = {
        operation.get("operationId"): (path, method)
        for path, path_item in openapi.get("paths", {}).items()
        for method, operation in path_item.items()
        if method in {"get", "post"} and isinstance(operation, dict) and operation.get("operationId")
    }
    for operation_id, path in routes.items():
        if operation_id not in operations:
            raise SystemExit(f"admin client operation is missing from OpenAPI: {operation_id}")
        if operation_id == "replayDeadLetter":
            if f"'{path}'" not in source and f'"{path}"' not in source:
                raise SystemExit(f"admin client route is not represented: {operation_id}")
        elif path not in source:
            raise SystemExit(f"admin client route is not represented: {operation_id}")
    if "credentials: 'include'" not in source or "X-Access-Reason" not in source:
        raise SystemExit("admin client must preserve authenticated provider headers")
    if "Idempotency-Key" not in source or "method: 'POST'" not in source:
        raise SystemExit("admin replay client must use POST and idempotency")
    forbidden = ("/students", "/applications", "/faculty", "/academic")
    if any(fragment in source for fragment in forbidden):
        raise SystemExit("admin client contains a business mutation route")


def main(root: Path) -> None:
    check_refs(root)
    for path in (root / "json-schema").rglob("*.json"):
        check_schema(path)
    for path in (root / "fixtures").glob("*.json"):
        check_fixture(path)
    openapi = load_yaml_strict(root / "openapi/v1/openapi.yaml")
    asyncapi = load_yaml_strict(root / "asyncapi/v1/asyncapi.yaml")
    ownership = load_yaml_strict(root / "ownership/commands.yaml")
    authorization = load_yaml_strict(root / "authorization/matrix.yaml")
    if (
        openapi.get("openapi") != "3.1.0"
        or openapi.get("servers") != [{"url": "/api/v1"}]
        or "Problem" not in openapi.get("components", {}).get("schemas", {})
    ):
        raise SystemExit("OpenAPI must be versioned under /api/v1 and declare Problem responses")
    if asyncapi.get("asyncapi") != "3.0.0" or "deadLetter" not in asyncapi.get("channels", {}):
        raise SystemExit("AsyncAPI 3 contract or DLQ channel is missing")
    require_executable_contracts(openapi, asyncapi, ownership, authorization)
    check_admin_client_contract(root, openapi)
    fixture = load_json_strict(root / "fixtures/executable-operations.json")
    validate_executable_fixture(root, openapi, fixture)
    examples = load_json_strict(root / "fixtures/admissions-document-examples.json")
    operation_entries = {
        operation.get("operationId"): operation
        for path_item in openapi.get("paths", {}).values()
        for operation in path_item.values()
        if isinstance(operation, dict) and operation.get("operationId")
    }
    for example in examples["restExamples"]:
        operation = operation_entries.get(example["operationId"])
        if operation is None:
            raise SystemExit(f"admissions REST example operation is missing: {example['operationId']}")
        required_headers = set(example.get("requiredHeaders", []))
        parameter_names = {
            parameter.get("$ref", "").rsplit("/", 1)[-1]
            for parameter in operation.get("parameters", [])
        }
        expected_headers = {"IdempotencyKey", "CorrelationId"}
        if not expected_headers.issubset(parameter_names) or required_headers != {
            "Idempotency-Key",
            "X-Correlation-Id",
        }:
            raise SystemExit(
                f"admissions REST example headers are incomplete: {example['operationId']}"
            )
        request_schema = (
            operation.get("requestBody", {})
            .get("content", {})
            .get("application/json", {})
            .get("schema")
        )
        if request_schema is None:
            raise SystemExit(
                f"admissions REST example has no request schema: {example['operationId']}"
            )
        validate_instance(
            example["body"],
            request_schema,
            root / "openapi/v1/openapi.yaml",
            openapi,
            f"$.restExamples.{example['operationId']}",
        )
    admissions_events = load_json_strict(root / "fixtures/admissions-events.json")["events"]
    for name, schema_name in (
        ("student.application.submitted", "application-submitted-event"),
        ("student.enrolled", "student-enrolled-event"),
    ):
        event = next(event for event in admissions_events if event["type"] == name)
        path = root / f"json-schema/v1/{schema_name}.schema.json"
        schema = load_json_strict(path)
        validate_instance(event, schema, path, schema, f"$.events.{name}")
    check_student_enrolled_compatibility(root)
    run_negative_self_checks(root, openapi, ownership, fixture)
    print("contract references, schemas, and synthetic fixtures passed")


if __name__ == "__main__":
    default_root = Path(__file__).resolve().parents[4] / "contracts"
    main(Path(sys.argv[1]) if len(sys.argv) > 1 else default_root)
