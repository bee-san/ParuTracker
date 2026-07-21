#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output_dir="${1:-$repo_root/artifacts/android}"
case "$output_dir" in
  /*) ;;
  *) output_dir="$repo_root/$output_dir" ;;
esac

for command in sha256sum unzip strings; do
  command -v "$command" >/dev/null 2>&1 || {
    printf '%s is required\n' "$command" >&2
    exit 1
  }
done

rm -rf "$output_dir"
mkdir -p "$output_dir"

(
  cd "$repo_root/android"
  ./gradlew --no-daemon clean \
    assembleGmsDebug assembleOssDebug \
    assembleGmsRelease assembleOssRelease
)

declare -A sources=(
  [parutracker-gms-debug.apk]="$repo_root/android/app/build/outputs/apk/gms/debug/app-gms-debug.apk"
  [parutracker-oss-debug.apk]="$repo_root/android/app/build/outputs/apk/oss/debug/app-oss-debug.apk"
  [parutracker-gms-release-candidate-unsigned.apk]="$repo_root/android/app/build/outputs/apk/gms/release/app-gms-release-unsigned.apk"
  [parutracker-oss-release-candidate-unsigned.apk]="$repo_root/android/app/build/outputs/apk/oss/release/app-oss-release-unsigned.apk"
)

for destination in "${!sources[@]}"; do
  source="${sources[$destination]}"
  [[ -s "$source" ]] || {
    printf 'expected Android artifact is missing: %s\n' "$source" >&2
    exit 1
  }
  unzip -tq "$source" >/dev/null
  cp "$source" "$output_dir/$destination"
done

for variant in debug release-candidate-unsigned; do
  gms_apk="$output_dir/parutracker-gms-$variant.apk"
  oss_apk="$output_dir/parutracker-oss-$variant.apk"
  if ! unzip -p "$gms_apk" 'classes*.dex' |
    strings |
    grep -F 'com/google/android/gms/location' >/dev/null; then
    printf 'GMS %s artifact does not contain the GMS location implementation\n' \
      "$variant" >&2
    exit 1
  fi
  if unzip -p "$oss_apk" 'classes*.dex' |
    strings |
    grep -F 'com/google/android/gms/location' >/dev/null; then
    printf 'OSS %s artifact unexpectedly contains GMS location classes\n' \
      "$variant" >&2
    exit 1
  fi
done

(
  cd "$output_dir"
  find . -maxdepth 1 -type f -name '*.apk' -printf '%P\n' |
    sort |
    xargs sha256sum >SHA256SUMS
  sha256sum --check SHA256SUMS
)

printf 'Android artifacts built and verified in %s\n' "$output_dir"
