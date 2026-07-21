#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
input_dir="${1:-$repo_root/artifacts/android}"
output_dir="${2:-$repo_root/artifacts/android-signed}"
version="${3:?version is required}"

for variable in ANDROID_KEYSTORE_BASE64 ANDROID_KEY_ALIAS \
  ANDROID_KEYSTORE_PASSWORD ANDROID_KEY_PASSWORD; do
  [[ -n "${!variable:-}" ]] || {
    printf '%s is required\n' "$variable" >&2
    exit 1
  }
done

if ! command -v apksigner >/dev/null 2>&1; then
  apksigner="$(
    find "${ANDROID_HOME:?ANDROID_HOME is required}/build-tools" \
      -type f -name apksigner -print |
      sort -V |
      tail -n 1
  )"
else
  apksigner="$(command -v apksigner)"
fi
[[ -x "$apksigner" ]] || {
  printf 'apksigner was not found\n' >&2
  exit 1
}

temporary_dir="$(mktemp -d)"
chmod 0700 "$temporary_dir"
cleanup() {
  status=$?
  rm -rf "$temporary_dir"
  return "$status"
}
trap cleanup EXIT

printf '%s' "$ANDROID_KEYSTORE_BASE64" |
  base64 --decode >"$temporary_dir/release.keystore"
chmod 0600 "$temporary_dir/release.keystore"

rm -rf "$output_dir"
mkdir -p "$output_dir"
for flavor in gms oss; do
  source="$input_dir/parutracker-$flavor-release-candidate-unsigned.apk"
  destination="$output_dir/parutracker-$flavor-$version.apk"
  [[ -s "$source" ]] || {
    printf 'unsigned release candidate is missing: %s\n' "$source" >&2
    exit 1
  }
  cp "$source" "$destination"
  "$apksigner" sign \
    --ks "$temporary_dir/release.keystore" \
    --ks-key-alias "$ANDROID_KEY_ALIAS" \
    --ks-pass env:ANDROID_KEYSTORE_PASSWORD \
    --key-pass env:ANDROID_KEY_PASSWORD \
    "$destination"
  "$apksigner" verify --verbose --print-certs "$destination"
done

(
  cd "$output_dir"
  find . -maxdepth 1 -type f -name '*.apk' -printf '%P\n' |
    sort |
    xargs sha256sum >SHA256SUMS
  sha256sum --check SHA256SUMS
)

printf 'Signed Android release artifacts written to %s\n' "$output_dir"
