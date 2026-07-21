#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

grep -F 'GNU AFFERO GENERAL PUBLIC LICENSE' LICENSE >/dev/null || {
  printf 'repository license is not the expected AGPL text\n' >&2
  exit 1
}

temporary_bin="$(mktemp -d)"
cleanup() {
  status=$?
  rm -rf "$temporary_bin"
  return "$status"
}
trap cleanup EXIT

GOBIN="$temporary_bin" GOWORK=off GOFLAGS=-mod=mod \
  go install github.com/google/go-licenses@v1.6.0
(
  cd server
  GOWORK=off "$temporary_bin/go-licenses" check ./... \
    --ignore github.com/bee-san/ParuTracker/server \
    --allowed_licenses=Apache-2.0,BSD-2-Clause,BSD-3-Clause,ISC,MIT,MPL-2.0
)

printf 'Server dependency license allowlist passed\n'
