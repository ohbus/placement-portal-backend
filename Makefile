# Canonical repository workflow. Helper scripts remain internal implementation details.

SHELL := /bin/bash
.SHELLFLAGS := -eu -o pipefail -c
.DEFAULT_GOAL := help

GRADLE ?= ./gradlew
COMPOSE ?= docker compose
COMPOSE_FILE ?= compose.yaml
COMPOSE_ARGS ?= -f $(COMPOSE_FILE)
OPENSPEC ?= openspec
NODE ?= node
PYTHON ?= python3
RUBY ?= ruby
TAIL ?= 100
HEALTH_ATTEMPTS ?= 30
HEALTH_WAIT ?= 2

CORE_SERVICES := postgres kafka keycloak minio mailpit clamav
APP_SERVICES := gateway-service platform-access-service
INIT_SERVICES := kafka-init minio-init
TELEMETRY_SERVICES := prometheus grafana tempo loki alloy alertmanager postgres-exporter

.PHONY: help doctor contracts privacy architecture telemetry format openspec test build clean projects self-checks check ci compose-config infra-up infra-up-telemetry infra-health infra-logs infra-down stack-up stack-health stack-logs stack-down

# `help` is read-only and needs only make/awk. It is safe for CI and prints the supported targets and evidence.
help: ## Show the canonical workflow targets.
	awk 'BEGIN {FS = ":.*## "} /^[a-zA-Z0-9_.-]+:.*## / {printf "%-24s %s\n", $$1, $$2}' $(MAKEFILE_LIST)

# `doctor` is read-only, needs Bash, Node, Python, Ruby, Java 25+, Docker Compose, and OpenSpec, and is safe for CI. Success prints the detected toolchain.
doctor: ## Check the supported local toolchain without changing repository or Docker state.
	for tool in bash awk find curl "$(NODE)" "$(PYTHON)" "$(RUBY)" java "$(firstword $(COMPOSE))" "$(firstword $(OPENSPEC))"; do \
		command -v "$$tool" >/dev/null || { echo "missing required tool: $$tool" >&2; exit 1; }; \
	done
	test -x "$(GRADLE)" || { echo "Gradle wrapper is not executable: $(GRADLE)" >&2; exit 1; }
	java_major="$$(java -version 2>&1 | awk -F '"' '/version/ { print $$2 + 0; exit }')"; \
	test "$${java_major:-0}" -ge 25 || { echo "Java 25+ is required; found $${java_major:-unknown}" >&2; exit 1; }
	"$(firstword $(COMPOSE))" version >/dev/null
	"$(OPENSPEC)" --version >/dev/null
	echo "doctor passed: Java 25+, Gradle wrapper, Docker Compose, OpenSpec, Node, Python, and Ruby"

# `contracts` is read-only, needs Node/Python/Ruby, is safe for CI, and proves JSON/YAML syntax, refs, schemas, fixtures, and ownership.
contracts: ## Validate contracts, schemas, fixtures, references, and ownership.
	bash scripts/verify-contracts.sh

# `privacy` is read-only, needs Node and Ruby, is safe for CI, and proves the privacy inventory and synthetic acceptance fixture remain coherent.
privacy: ## Validate privacy contracts and synthetic privacy acceptance evidence.
	bash scripts/verify-privacy.sh

# `architecture` is read-only, needs ripgrep, is safe for CI, and proves service persistence and dependency boundaries.
architecture: ## Check service ownership and cross-service dependency boundaries.
	bash scripts/verify-architecture.sh

# `telemetry` is read-only, needs ripgrep and Node, is safe for CI, and proves the privacy-safe telemetry defaults and smoke fixture.
telemetry: ## Validate telemetry defaults and the PII-free smoke fixture.
	bash scripts/verify-telemetry.sh

# `format` is read-only, needs ripgrep, is safe for CI, and proves the repository has no trailing whitespace.
format: ## Check repository formatting invariants.
	bash scripts/verify-format.sh

# `openspec` is read-only, needs the OpenSpec CLI, is safe for CI, and proves all OpenSpec artifacts pass strict validation.
openspec: ## Run strict OpenSpec validation.
	"$(OPENSPEC)" validate --all --strict --no-interactive

# `test` is read-only apart from ignored Gradle cache/build output, needs Java 25+, is safe for CI, and proves all configured service tests pass.
test: ## Run all Gradle service tests.
	"$(GRADLE)" test

# `build` writes only ignored Gradle output, needs Java 25+, is safe for CI, and proves the complete Gradle build succeeds.
build: ## Build all services and artifacts.
	"$(GRADLE)" build

# `clean` removes ignored Gradle build output, needs Java 25+, is safe for CI but destructive to local build caches, and proves a clean task completes.
clean: ## Remove Gradle build output.
	"$(GRADLE)" clean

# `projects` is read-only, needs Java 25+, is safe for CI, and prints the Gradle project graph.
projects: ## List Gradle projects.
	"$(GRADLE)" projects

# `self-checks` writes only ignored Gradle output, needs Java 25+, is safe for CI, and proves reliability and privacy behavior through executable assertions.
self-checks: ## Run foundation reliability and audit privacy self-checks.
	"$(GRADLE)" :services:platform-runtime:foundationSelfCheck :services:audit-service:privacySelfCheck

# `check` is Docker-free and read-only apart from ignored Gradle output; it needs the validation toolchain plus Java 25+, is safe for CI, and is the repository validation gate.
check: format contracts privacy architecture telemetry openspec test ## Run the Docker-free repository validation gate.
	@echo "repository check passed"

# `ci` is Docker-free and writes only ignored Gradle output; it needs the full validation toolchain plus Java 25+, is safe for CI, and proves the CI-equivalent gate, build, and executable self-checks.
ci: doctor check build self-checks ## Run the authoritative CI-equivalent gate.
	@echo "CI gate passed"

# `compose-config` is read-only, needs Docker Compose and Python, is safe for CI, and proves the core, application, and telemetry Compose configuration resolves with health-gated topology.
compose-config: ## Validate the local Compose configuration.
	$(COMPOSE) $(COMPOSE_ARGS) --profile app --profile telemetry config --format json | \
	$(PYTHON) -c 'import json, sys; services = json.load(sys.stdin)["services"]; long_running = "$(CORE_SERVICES) $(APP_SERVICES) $(TELEMETRY_SERVICES)".split(); missing = [service for service in long_running if service not in services or "healthcheck" not in services[service]]; implicit = [(service, dependency) for service, definition in services.items() for dependency, condition in definition.get("depends_on", {}).items() if not isinstance(condition, dict) or condition.get("condition", "service_started") == "service_started"]; errors = ([f"missing healthcheck: {service}" for service in missing] + [f"implicit service_started dependency: {service} -> {dependency}" for service, dependency in implicit]); print("\n".join(errors), file=sys.stderr) if errors else None; raise SystemExit(1 if errors else 0)'
	echo "compose configuration passed"

# `infra-up` mutates local Docker containers and named volumes but not repository files; it needs Docker Compose and is not a CI validation target. Success means the core stack was requested.
infra-up: ## Start the core local infrastructure stack.
	$(COMPOSE) $(COMPOSE_ARGS) up -d

# `infra-up-telemetry` mutates local Docker containers and named volumes but not repository files; it needs Docker Compose and is not a CI validation target. Success means core plus telemetry were requested.
infra-up-telemetry: ## Start core infrastructure with the telemetry profile.
	$(COMPOSE) $(COMPOSE_ARGS) --profile telemetry up -d

# `infra-health` is read-only against Docker state, needs Docker Compose and awk, is safe for CI only when Docker is intentionally provisioned, and proves core health plus readiness of any started telemetry services.
infra-health: ## Verify core health and started telemetry readiness.
	attempt=1; \
	while (( $$attempt <= $(HEALTH_ATTEMPTS) )); do \
		rows="$$( $(COMPOSE) $(COMPOSE_ARGS) ps --all --format '{{.Service}}|{{.State}}|{{.Health}}|{{.ExitCode}}' )"; \
		ready=true; \
		for service in $(CORE_SERVICES); do \
			line="$$(printf '%s\n' "$$rows" | awk -F '|' -v service="$$service" '$$1 == service { print; exit }')"; \
			[[ "$$line" == "$$service|running|healthy|0" ]] || ready=false; \
		done; \
		for service in $(INIT_SERVICES); do \
			line="$$(printf '%s\n' "$$rows" | awk -F '|' -v service="$$service" '$$1 == service { print; exit }')"; \
			[[ "$$line" == "$$service|exited||0" ]] || ready=false; \
		done; \
		for service in $(TELEMETRY_SERVICES); do \
			line="$$(printf '%s\n' "$$rows" | awk -F '|' -v service="$$service" '$$1 == service { print; exit }')"; \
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
	$(COMPOSE) $(COMPOSE_ARGS) --profile telemetry down

stack-up: ## Build and start the gateway and platform-access services with local dependencies.
	$(COMPOSE) $(COMPOSE_ARGS) --profile app up -d --build

stack-health: ## Verify the local application services are reachable.
	$(COMPOSE) $(COMPOSE_ARGS) --profile app ps
	curl --fail --silent --show-error http://localhost:8080/api/v1/health >/dev/null
	curl --fail --silent --show-error http://localhost:8081/api/v1/health >/dev/null
	echo "application stack health passed"

stack-logs: ## Show recent application service logs.
	$(COMPOSE) $(COMPOSE_ARGS) --profile app logs --tail="$(TAIL)" gateway-service platform-access-service

stack-down: ## Stop the application stack while preserving dependency volumes.
	$(COMPOSE) $(COMPOSE_ARGS) --profile app down
