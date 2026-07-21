SHELL := /usr/bin/env bash
.DEFAULT_GOAL := help

.PHONY: help test test-server test-android lint lint-server lint-android \
	build build-server build-android compose-up compose-down compose-logs \
	e2e operations verify-backup-restore verify-migrations openapi-validate \
	android-artifacts license-check release-evidence workflow-validate verify clean

help: ## Show available targets.
	@awk 'BEGIN {FS = ":.*## "; printf "ParuTracker development targets:\n\n"} /^[a-zA-Z0-9_-]+:.*## / {printf "  %-20s %s\n", $$1, $$2}' $(MAKEFILE_LIST)

test: test-server test-android ## Run all unit tests.

test-server: ## Run Go tests.
	cd server && go test ./...

test-android: ## Run Android JVM tests for both flavors.
	cd android && ./gradlew testGmsDebugUnitTest testOssDebugUnitTest

lint: lint-server lint-android openapi-validate ## Run all static checks.

lint-server: ## Run Go formatting and vet checks.
	@test -z "$$(find server -path server/vendor -prune -o -type f -name '*.go' -exec gofmt -l {} +)" || (find server -path server/vendor -prune -o -type f -name '*.go' -exec gofmt -l {} +; exit 1)
	cd server && go vet ./...

lint-android: ## Run Android lint for both flavors.
	cd android && ./gradlew lintGmsDebug lintOssDebug

build: build-server build-android ## Build server and Android variants.

build-server: ## Build the server binary.
	cd server && go build -trimpath -o bin/parutracker ./cmd/parutracker

build-android: ## Build GMS and OSS debug APKs.
	cd android && ./gradlew assembleGmsDebug assembleOssDebug

android-artifacts: ## Build checksummed GMS/OSS debug and release candidates.
	./tools/build-android-artifacts.sh artifacts/android

openapi-validate: ## Validate the OpenAPI document and examples.
	./tools/validate-openapi.sh

license-check: ## Enforce the server dependency license allowlist.
	./tools/check-licenses.sh

workflow-validate: ## Run actionlint and ShellCheck in pinned containers.
	./tools/validate-workflows.sh

release-evidence: ## Validate physical-device evidence for VERSION=x.y.z.
	@test -n "$(VERSION)" || (printf 'VERSION is required\n' >&2; exit 1)
	./tools/check-release-evidence.sh "$(VERSION)"

compose-up: ## Start a local ParuTracker deployment.
	./tools/deploy-compose.sh

compose-down: ## Stop the local deployment.
	docker compose down

compose-logs: ## Follow server and database logs.
	docker compose logs -f server db

e2e: ## Run server and Compose end-to-end acceptance tests.
	./tools/verify-compose.sh

verify-backup-restore: ## Prove backup destruction, fresh restore, and upgrade.
	./tools/verify-backup-restore.sh

verify-migrations: ## Prove migration locking and transactional recovery.
	./tools/verify-migrations.sh

operations: verify-backup-restore verify-migrations ## Run destructive isolated operations drills.

verify: lint test build e2e operations ## Run the complete local verification gate.

clean: ## Remove generated build outputs.
	rm -rf server/bin server/coverage.out server/coverage.html android/.gradle android/app/build artifacts
