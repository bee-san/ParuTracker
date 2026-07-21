#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

tag="${1:?usage: check-release-evidence.sh VERSION}"
semver='^v?(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(-((0|[1-9][0-9]*|[0-9]*[A-Za-z-][0-9A-Za-z-]*)(\.(0|[1-9][0-9]*|[0-9]*[A-Za-z-][0-9A-Za-z-]*))*))?$'
if [[ ! "$tag" =~ $semver ]]; then
  printf 'release tag must be exact SemVer without build metadata: %s\n' \
    "$tag" >&2
  exit 1
fi
version="${tag#v}"
evidence="docs/release-validation/$version.md"

[[ -f "$evidence" ]] || {
  printf 'release blocked: physical-device evidence is absent: %s\n' "$evidence" >&2
  exit 1
}
[[ "$(realpath "$evidence")" != "$(realpath docs/release-validation/TEMPLATE.md)" ]] || {
  printf 'release blocked: the template is not release evidence\n' >&2
  exit 1
}

grep -Fx '**Release decision:** PASS' "$evidence" >/dev/null || {
  printf 'release blocked: Release decision must be PASS\n' >&2
  exit 1
}
grep -Fx '**Final decision:** PASS' "$evidence" >/dev/null || {
  printf 'release blocked: Final decision must be PASS\n' >&2
  exit 1
}

if grep -Ein \
  'NOT VALIDATED|(^|[^A-Za-z])(TBD|TODO)([^A-Za-z]|$)|\[name/date/result\]|PLACEHOLDER' \
  "$evidence" >/dev/null; then
  printf 'release blocked: evidence contains an unfinished marker\n' >&2
  exit 1
fi
if grep -En '^\|([^|]*\|)*[[:space:]]*\|' "$evidence" |
  grep -Ev '^\|[[:space:]]*-+' >/dev/null; then
  printf 'release blocked: evidence contains an empty table cell\n' >&2
  exit 1
fi

for heading in \
  '## Device matrix' \
  '## Lifecycle and recovery' \
  '## Twenty-four-hour field scenarios' \
  '## OEM behavior' \
  '## Security and operations' \
  '## Play and privacy release record' \
  '## Sign-off'; do
  grep -Fx "$heading" "$evidence" >/dev/null || {
    printf 'release blocked: evidence is missing %s\n' "$heading" >&2
    exit 1
  }
done

for owner in 'Android owner' 'Server/operations owner' \
  'Privacy/security reviewer' 'Release owner'; do
  grep -Ei "^- ${owner}: .*(PASS|APPROVED)" "$evidence" >/dev/null || {
    printf 'release blocked: %s sign-off is incomplete\n' "$owner" >&2
    exit 1
  }
done

checksum_count="$(
  { grep -Eo '[a-fA-F0-9]{64}' "$evidence" || true; } |
    tr 'A-F' 'a-f' |
    sort -u |
    wc -l
)"
((checksum_count >= 2)) || {
  printf 'release blocked: evidence needs distinct server and Android SHA-256 values\n' >&2
  exit 1
}

printf 'Release evidence gate passed: %s\n' "$evidence"
