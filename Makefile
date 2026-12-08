# Canonical repository workflow. Helper scripts remain internal implementation details.

SHELL := /bin/bash
.SHELLFLAGS := -eu -o pipefail -c
.DEFAULT_GOAL := help

GRADLE ?= ./gradlew
COMPOSE ?= docker compose
COMPOSE_FILE ?= compose.yaml
COMPOSE_PROJECT_NAME ?= placement-portal-local
COMPOSE_ARGS ?= -p $(COMPOSE_PROJECT_NAME) -f $(COMPOSE_FILE)
OPENSPEC ?= openspec
NODE ?= node
PYTHON ?= python3
UV ?= uv
TAIL ?= 100
HEALTH_ATTEMPTS ?= 20
HEALTH_WAIT ?= 10
GRADLE_OUTPUT_LOCK ?= $(CURDIR)/.gradle-output.lock

CORE_SERVICES := postgres kafka keycloak minio mailpit clamav
APP_SERVICES := gateway-service platform-access-service admissions-student-service academics-attendance-service finance-service assessment-result-service communication-service document-service audit-service analytics-service admin-service
INIT_SERVICES := kafka-init minio-init
MIGRATION_SERVICES := platform-access-migration admissions-student-migration academics-attendance-migration finance-migration assessment-result-migration communication-migration document-migration audit-migration analytics-migration admin-db-init admin-migration
TELEMETRY_SERVICES := prometheus grafana tempo loki alloy alertmanager postgres-exporter

.PHONY: help doctor contracts errors imports security-config security-matrix privacy architecture telemetry format openspec kotlin-runtime-contracts kotlin-migration-baseline kotlin-migration-strict test integration-test recovery-evidence build clean projects self-checks check ci compose-config infra-up infra-up-telemetry infra-health infra-logs infra-down stack-up stack-health stack-e2e stack-logs stack-down core-up full-up full-down core-verification full-verification docker-runtime-evidence package package-smoke

# Serialize only commands that can mutate this checkout's shared Gradle output.
# `mkdir` is the portable atomic lock primitive; EXIT cleanup also runs on the
# explicit signal exits below, while a hard kill leaves no safe owner to clean.
define run-gradle-locked
	lock_dir="$(GRADLE_OUTPUT_LOCK)"; \
	while ! mkdir "$$lock_dir" 2>/dev/null; do sleep 1; done; \
	cleanup() { rmdir "$$lock_dir" 2>/dev/null || true; }; \
	trap cleanup EXIT; \
	trap 'exit 129' HUP; \
	trap 'exit 130' INT; \
	trap 'exit 143' TERM; \
	$(1)
endef

# `help` is read-only and needs only make/awk. It is safe for CI and prints the supported targets and evidence.
help: ## Show the canonical workflow targets.
	awk 'BEGIN {FS = ":.*## "} /^[a-zA-Z0-9_.-]+:.*## / {printf "%-24s %s\n", $$1, $$2}' $(MAKEFILE_LIST)

# `doctor` is read-only, needs Bash, ripgrep, Node, Python, uv, Java 25+, Docker Compose, and OpenSpec, and is safe for CI. Success prints the detected toolchain.
doctor: ## Check the supported local toolchain without changing repository or Docker state.
	for tool in bash awk find curl rg "$(NODE)" "$(PYTHON)" "$(UV)" java "$(firstword $(COMPOSE))" "$(firstword $(OPENSPEC))"; do \
		command -v "$$tool" >/dev/null || { echo "missing required tool: $$tool" >&2; exit 1; }; \
	done
	test -x "$(GRADLE)" || { echo "Gradle wrapper is not executable: $(GRADLE)" >&2; exit 1; }
	java_major="$$(java -version 2>&1 | awk -F '"' '/version/ { print $$2 + 0; exit }')"; \
	test "$${java_major:-0}" -ge 25 || { echo "Java 25+ is required; found $${java_major:-unknown}" >&2; exit 1; }
	"$(firstword $(COMPOSE))" version >/dev/null
	"$(UV)" --version >/dev/null
	"$(OPENSPEC)" --version >/dev/null
	echo "doctor passed: Java 25+, Gradle wrapper, Docker Compose, OpenSpec, Node, Python, and uv"

# `contracts` is read-only, needs Python/uv, is safe for CI, and proves JSON/YAML syntax, refs, schemas, fixtures, and ownership.
contracts: ## Validate contracts, schemas, fixtures, references, and ownership.
	$(UV) run --project tools --locked python -m portal_tools.checks.verify_contracts

# `errors` is read-only and validates the governed error catalog before code or contract checks consume it.
errors: ## Validate the governed error catalog and reporting policy.
	$(UV) run --project tools --locked python -m portal_tools.checks.error_catalog contracts

# `imports` is read-only and checks Java/Kotlin source for fully qualified references outside package/import declarations.
imports: ## Enforce imported package references in JVM source.
	$(UV) run --project tools --locked python -m portal_tools.checks.package_references

security-config: ## Verify JWT trust configuration fails closed outside the local profile.
	$(UV) run --project tools --locked python -m portal_tools.checks.security_config

security-matrix: ## Verify the checked-in tenant, MFA, privacy, expiry, immutability, and redaction matrix.
	$(UV) run --project tools --locked python -m portal_tools.checks.security_matrix

# `privacy` is read-only, needs Python/uv, is safe for CI, and proves the privacy inventory and synthetic acceptance fixture remain coherent.
privacy: ## Validate privacy contracts and synthetic privacy acceptance evidence.
	$(UV) run --project tools --locked python -m portal_tools.checks.privacy

# `architecture` is read-only, needs Python/uv, is safe for CI, and proves service persistence and dependency boundaries.
architecture: ## Check service ownership and cross-service dependency boundaries.
	$(UV) run --project tools --locked python -m portal_tools.checks.architecture

# `telemetry` is read-only, needs ripgrep and Node, is safe for CI, and proves the privacy-safe telemetry defaults and smoke fixture.
telemetry: ## Validate telemetry defaults and the PII-free smoke fixture.
	bash scripts/verify-telemetry.sh

# `format` is read-only, needs Python/uv, is safe for CI, and proves the repository has no trailing whitespace.
format: ## Check repository formatting invariants.
	$(UV) run --project tools --locked python -m portal_tools.checks.format

# `openspec` is read-only, needs the OpenSpec CLI, is safe for CI, and proves all OpenSpec artifacts pass strict validation.
openspec: ## Run strict OpenSpec validation.
	"$(OPENSPEC)" validate --all --strict --no-interactive

kotlin-migration-baseline: ## Verify the frozen pre-migration inventory and contract fixture hashes.
	$(UV) run --project tools --locked python -m portal_tools.checks.kotlin_migration_boundary --mode baseline

kotlin-runtime-contracts: ## Verify Kotlin package, coroutine, and telemetry safety boundaries.
	$(UV) run --project tools --locked python -m portal_tools.checks.kotlin_runtime_contracts

kotlin-migration-strict: ## Fail if any in-scope Java source remains after the Kotlin cutover.
	$(UV) run --project tools --locked python -m portal_tools.checks.kotlin_migration_boundary --mode strict

native-image-capability: ## Report whether a real native-image toolchain is available.
	bash scripts/check-native-image-capability.sh

# `test` is read-only apart from ignored Gradle cache/build output, needs Java 25+, is safe for CI, and proves all configured service tests pass.
test: ## Run all Gradle service tests.
	$(call run-gradle-locked,"$(GRADLE)" test)

# `integration-test` requires Docker and runs opt-in database/outbox integration tests; the
# aggregate coverage gate belongs to `test` because this target intentionally selects only integration classes.
integration-test: ## Run PostgreSQL migration and reliability integration tests.
	$(call run-gradle-locked,TESTCONTAINERS_ENABLED=true "$(GRADLE)" :services:platform-access-service:test --tests '*IntegrationTest' -DTESTCONTAINERS_ENABLED=true -x jacocoTestCoverageVerification)

# `recovery-evidence` requires Docker and runs every named synthetic failure/recovery test in the catalog.
recovery-evidence: ## Run the checked-in recovery evidence matrix.
	TESTCONTAINERS_ENABLED=true $(UV) run --project tools --locked python -m portal_tools.checks.run_recovery_evidence

# `build` writes only ignored Gradle output, needs Java 25+, is safe for CI, and proves the complete Gradle build succeeds.
build: ## Build all services and artifacts.
	$(call run-gradle-locked,"$(GRADLE)" build)

# `clean` removes ignored Gradle build output, needs Java 25+, is safe for CI but destructive to local build caches, and proves a clean task completes.
clean: ## Remove Gradle build output.
	$(call run-gradle-locked,"$(GRADLE)" clean)

# `projects` is read-only, needs Java 25+, is safe for CI, and prints the Gradle project graph.
projects: ## List Gradle projects.
	"$(GRADLE)" projects

# `self-checks` writes only ignored Gradle output, needs Java 25+, is safe for CI, and proves reliability and privacy behavior through executable assertions.
self-checks: ## Run foundation reliability and audit privacy self-checks.
	$(call run-gradle-locked,"$(GRADLE)" :services:platform-runtime:foundationSelfCheck :services:audit-service:privacySelfCheck)

# `check` is Docker-free and read-only apart from ignored Gradle output; it needs the validation toolchain plus Java 25+, is safe for CI, and is the repository validation gate.
check: format errors imports security-config security-matrix contracts privacy architecture telemetry kotlin-runtime-contracts openspec test ## Run the Docker-free repository validation gate.
	@echo "repository check passed"

# `ci` writes only ignored Gradle output; it needs the full validation toolchain, Java 25+, and Docker for the required Testcontainers reliability proof.
ci: doctor check build self-checks integration-test ## Run the authoritative CI-equivalent gate.
	@echo "CI gate passed"

# `compose-config` is read-only, needs Docker Compose and Python, is safe for CI, and proves the core, application, and telemetry Compose configuration resolves with health-gated topology.
compose-config: ## Validate the local Compose configuration.
	$(COMPOSE) $(COMPOSE_ARGS) --profile app --profile telemetry config --format json | \
	$(PYTHON) -c 'import json, sys; services = json.load(sys.stdin)["services"]; long_running = "$(CORE_SERVICES) $(APP_SERVICES) $(TELEMETRY_SERVICES)".split(); migrations = "$(MIGRATION_SERVICES)".split(); missing = [service for service in long_running if service not in services or "healthcheck" not in services[service]]; missing_migrations = [service for service in migrations if service not in services or services[service].get("restart") != "no"]; implicit = [(service, dependency) for service, definition in services.items() for dependency, condition in definition.get("depends_on", {}).items() if not isinstance(condition, dict) or condition.get("condition", "service_started") == "service_started"]; invalid_tmpfs = [(service, mount) for service, definition in services.items() for mount in definition.get("tmpfs", []) if not mount.startswith("/")]; errors = ([f"invalid tmpfs mount: {service} -> {mount}" for service, mount in invalid_tmpfs] + [f"missing healthcheck: {service}" for service in missing] + [f"migration is not one-shot: {service}" for service in missing_migrations] + [f"implicit service_started dependency: {service} -> {dependency}" for service, dependency in implicit]); print("\n".join(errors), file=sys.stderr) if errors else None; raise SystemExit(1 if errors else 0)'
	echo "compose configuration passed"

# `infra-up` mutates local Docker containers and named volumes but not repository files; it needs Docker Compose and is not a CI validation target. Success means the core stack was requested.
infra-up: ## Start the core local infrastructure stack.
	$(COMPOSE) $(COMPOSE_ARGS) up -d

# `infra-up-telemetry` mutates local Docker containers and named volumes but not repository files; it needs Docker Compose and is not a CI validation target. Success means core plus telemetry were requested.
infra-up-telemetry: ## Start core infrastructure with the telemetry profile.
	$(COMPOSE) $(COMPOSE_ARGS) --profile telemetry up -d

# `infra-health` is read-only against Docker state, needs Docker Compose and awk, is safe for CI only when Docker is intentionally provisioned, and proves core health plus readiness of any started telemetry services.
infra-health: ## Verify core health and started telemetry readiness.
	if ! [[ "$(HEALTH_ATTEMPTS)" =~ ^[1-9][0-9]*$$ ]]; then echo "HEALTH_ATTEMPTS must be a positive integer" >&2; exit 1; fi; \
	attempt=1; \
	while (( $$attempt <= $(HEALTH_ATTEMPTS) )); do \
		rows="$$( $(COMPOSE) $(COMPOSE_ARGS) ps --all --format '{{.Service}}|{{.State}}|{{.Health}}|{{.ExitCode}}' )"; \
		ready=true; \
		for service in $(CORE_SERVICES); do \
			line="$$(awk -F '|' -v service="$$service" '$$1 == service { print; exit }' <<<"$$rows")"; \
			[[ "$$line" == "$$service|running|healthy|0" ]] || ready=false; \
		done; \
		for service in $(INIT_SERVICES); do \
			line="$$(awk -F '|' -v service="$$service" '$$1 == service { print; exit }' <<<"$$rows")"; \
			[[ "$$line" == "$$service|exited||0" ]] || ready=false; \
		done; \
		for service in $(TELEMETRY_SERVICES); do \
			line="$$(awk -F '|' -v service="$$service" '$$1 == service { print; exit }' <<<"$$rows")"; \
			if [[ -n "$$line" && "$$line" != "$$service|running|healthy|0" ]]; then ready=false; fi; \
		done; \
		if $$ready; then printf '%s\n' "$$rows"; echo "infrastructure health passed"; exit 0; fi; \
		if (( $$attempt == $(HEALTH_ATTEMPTS) )); then printf '%s\n' "$$rows"; echo "infrastructure health failed after $(HEALTH_ATTEMPTS) attempts" >&2; exit 1; fi; \
		sleep $(HEALTH_WAIT); \
		attempt=$$((attempt + 1)); \
	done

# `infra-logs` is read-only against Docker state, needs Docker Compose, is safe for CI diagnostics, and prints recent stack logs without changing containers or volumes.
infra-logs: ## Show recent local infrastructure logs.
	$(COMPOSE) $(COMPOSE_ARGS) logs --tail="$(TAIL)"

# `infra-down` mutates all local Docker containers across core and telemetry profiles but deliberately preserves named volumes; it needs Docker Compose and is not a CI validation target. Success means the project stack was stopped and removed.
infra-down: ## Stop and remove the local stack while preserving named volumes.
	$(COMPOSE) $(COMPOSE_ARGS) --profile app --profile telemetry down

stack-up: ## Build and start the gateway and platform-access services with local dependencies.
	$(COMPOSE) $(COMPOSE_ARGS) --profile app up -d --build

stack-health: ## Verify the local application services are reachable.
	if ! [[ "$(HEALTH_ATTEMPTS)" =~ ^[1-9][0-9]*$$ ]]; then echo "HEALTH_ATTEMPTS must be a positive integer" >&2; exit 1; fi; \
	attempt=1; \
	while (( $$attempt <= $(HEALTH_ATTEMPTS) )); do \
		rows="$$( $(COMPOSE) $(COMPOSE_ARGS) --profile app ps --all --format '{{.Service}}|{{.State}}|{{.Health}}|{{.ExitCode}}' )"; \
		ready=true; \
		for service in $(APP_SERVICES); do \
			line="$$(awk -F '|' -v service="$$service" '$$1 == service { print; exit }' <<<"$$rows")"; \
			[[ "$$line" == "$$service|running|healthy|0" ]] || ready=false; \
		done; \
		if $$ready && \
			curl --fail --silent --show-error --max-time 5 http://localhost:8080/api/v1/health >/dev/null 2>&1 && \
			curl --fail --silent --show-error --max-time 5 http://localhost:8081/api/v1/health >/dev/null 2>&1; then \
			printf '%s\n' "$$rows"; echo "application stack health passed"; exit 0; \
		fi; \
		if (( $$attempt == $(HEALTH_ATTEMPTS) )); then \
			printf '%s\n' "$$rows"; echo "application stack health failed after $(HEALTH_ATTEMPTS) attempts" >&2; exit 1; \
		fi; \
		sleep $(HEALTH_WAIT); \
		attempt=$$((attempt + 1)); \
	done

stack-e2e: stack-up stack-health ## Run the authenticated synthetic gateway-to-Kafka application journey.
	bash scripts/stack-e2e.sh

stack-logs: ## Show recent application service logs.
	$(COMPOSE) $(COMPOSE_ARGS) --profile app logs --tail="$(TAIL)" gateway-service platform-access-service

stack-down: ## Stop the application stack while preserving dependency volumes.
	$(COMPOSE) $(COMPOSE_ARGS) --profile app down

core-up: ## Build and start every application service and core dependency.
	$(COMPOSE) $(COMPOSE_ARGS) --profile app up -d --build

full-up: ## Build and start the isolated full application and telemetry stack.
	$(COMPOSE) $(COMPOSE_ARGS) --profile app --profile telemetry up -d --build

full-down: ## Remove only this project's full stack and named volumes.
	$(COMPOSE) $(COMPOSE_ARGS) --profile app --profile telemetry down --volumes --remove-orphans

core-verification: ## Rebuild, verify, exercise, and tear down an isolated core stack.
	FULL_TELEMETRY=false bash scripts/full-verification.sh

package: ## Build JVM artifacts and emit checksums plus a CycloneDX evidence file.
	$(call run-gradle-locked,bash scripts/package-artifacts.sh)

package-smoke: package ## Verify a packaged application artifact has checksum and SBOM evidence.
	test -s build/package-evidence/checksums.sha256
	test -s build/package-evidence/bom.json
	$(NODE) -e 'const b=require("./build/package-evidence/bom.json"); if (b.bomFormat !== "CycloneDX" || !Array.isArray(b.components) || !b.components.some(c => c.type === "library" && c.purl && c.hashes?.some(h => h.alg === "SHA-256" && /^[a-f0-9]{64}$$/.test(h.content)))) process.exit(1)'
	echo "package smoke passed"

full-verification: ## Rebuild, verify, exercise, and tear down an isolated full stack.
	bash scripts/full-verification.sh

docker-runtime-evidence: ## Verify the running application containers are hardened Docker runtimes.
	bash scripts/verify-docker-runtime.sh
