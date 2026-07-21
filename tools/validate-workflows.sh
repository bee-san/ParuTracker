#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

docker run --rm \
  --volume "$repo_root:/repo:ro" \
  --workdir /repo \
  rhysd/actionlint:1.7.12

docker run --rm \
  --volume "$repo_root:/repo:ro" \
  --workdir /repo \
  koalaman/shellcheck:v0.10.0 \
  --external-sources \
  --exclude SC2016 \
  tools/*.sh

printf 'Workflow YAML and shell validation passed\n'
