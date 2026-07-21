#!/usr/bin/env bash
set -euo pipefail

layout="${1:?usage: generate-container-sboms.sh OCI_LAYOUT OUTPUT_PREFIX}"
output_prefix="${2:?usage: generate-container-sboms.sh OCI_LAYOUT OUTPUT_PREFIX}"
index="$layout/index.json"

for command in jq syft; do
  command -v "$command" >/dev/null 2>&1 || {
    printf '%s is required\n' "$command" >&2
    exit 1
  }
done
[[ -f "$index" ]] || {
  printf 'OCI layout index is missing: %s\n' "$index" >&2
  exit 1
}

original_index="$(mktemp)"
next_index="$layout/index.json.next"
cp "$index" "$original_index"

cleanup() {
  status=$?
  cp "$original_index" "$index" 2>/dev/null || true
  rm -f "$original_index" "$next_index"
  return "$status"
}
trap cleanup EXIT

nested_digest="$(
  jq --exit-status --raw-output '
    if (.manifests | length) == 1
      and .manifests[0].mediaType == "application/vnd.oci.image.index.v1+json"
    then .manifests[0].digest
    else error("expected one nested OCI image index")
    end
  ' "$original_index"
)"
nested_index="$layout/blobs/sha256/${nested_digest#sha256:}"
[[ -f "$nested_index" ]] || {
  printf 'nested OCI image index is missing: %s\n' "$nested_index" >&2
  exit 1
}

for architecture in amd64 arm64; do
  descriptor="$(
    jq --exit-status --compact-output --arg architecture "$architecture" '
      [
        .manifests[]
        | select(
            .platform.os == "linux"
            and .platform.architecture == $architecture
          )
      ]
      | if length == 1 then .[0]
        else error("expected one manifest for linux/" + $architecture)
        end
    ' "$nested_index"
  )"
  jq --null-input --argjson descriptor "$descriptor" '{
    schemaVersion: 2,
    mediaType: "application/vnd.oci.image.index.v1+json",
    manifests: [$descriptor]
  }' >"$next_index"
  mv "$next_index" "$index"

  syft "oci-dir:$layout" \
    --platform "linux/$architecture" \
    --output "spdx-json=$output_prefix-$architecture.spdx.json"
done

printf 'Generated amd64 and arm64 SPDX SBOMs from %s\n' "$layout"
