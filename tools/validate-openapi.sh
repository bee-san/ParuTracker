#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

test -f api/openapi.yaml
npx --yes @redocly/cli@1.34.5 lint api/openapi.yaml

for example in api/examples/*.json; do
  jq --exit-status . "$example" >/dev/null
done
