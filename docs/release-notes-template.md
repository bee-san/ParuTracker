# ParuTracker VERSION

**Release status:** DRAFT - DO NOT PUBLISH

Delete this instruction when publishing. Release notes describe tested
behavior, not planned behavior. Link the completed
`docs/release-validation/<version>.md`; do not publish a release while its
decision is `NOT VALIDATED`.

The release workflow accepts exact semantic tags without build metadata (OCI
tags cannot represent `+metadata` exactly), sets `make_latest: false`, and runs
`tools/check-release-evidence.sh`. It must fail if the versioned record is
absent, contains unfinished/empty evidence, lacks required SHA-256 values or
sign-offs, or does not have both decisions set to `PASS`. Never change the gate
to infer physical-device, OEM, or battery results from CI/emulators.

Canonical releases and corresponding source:
<https://github.com/bee-san/ParuTracker/releases>.

## Summary

Describe the user-visible and operator-visible changes in this release.

## Safety and reliability limitations

ParuTracker is not an emergency service, crash detector, or personal safety
monitor. Location may be delayed, missing, or inaccurate because of Android,
sensor, battery, network, ingress, or server behavior. Never rely on it to
decide whether someone is safe or delay contacting emergency services.

List release-specific capture gaps, unsupported devices/OS versions, battery
findings, policy status, algorithm limitations, and unresolved defects:

- TBD

## Privacy and consent changes

State whether collection fields, purposes, recipients, retention, sharing
boundaries, permissions, SDKs, exports, or deletion behavior changed. Link the
published privacy policy and summarize any fresh notice/consent required.

## Android artifacts

<!-- markdownlint-disable MD013 -->

| Artifact | Package/application ID | Version code | Min/target SDK | SHA-256 | Signature |
| --- | --- | --- | --- | --- | --- |
| GMS APK/AAB | | | | | |
| OSS APK | | | | | |

<!-- markdownlint-enable MD013 -->

Record Play review status without implying approval while review is pending.
Link the final SBOM, provenance, and disclosure/declaration evidence.
Record checksums for GMS/OSS debug and unsigned release candidates used in CI
as well as the final signed release APKs.

## Server artifacts

| Architecture | Image reference pinned by digest | SHA-256/signature |
| --- | --- | --- |
| `linux/amd64` | | |
| `linux/arm64` | | |

Link source archive, SBOM, build provenance, and signature verification
instructions. Operators who modify ParuTracker and provide network access must
meet the `AGPL-3.0-or-later` corresponding-source requirements. The canonical
source URL is <https://github.com/bee-san/ParuTracker>.

The workflow must publish only the exact semantic image tag and digest, never
`latest`, and must include both `linux/amd64` and `linux/arm64` application
manifests. Record any architecture limitation of the bundled PostGIS image
separately.

## Installation

Link [Deployment](deployment.md) and state all required configuration,
supported PostGIS version, and fresh-install verification. Never tell operators
to use an unpinned `latest` image.

## Upgrade and migrations

- Supported source versions and required intermediate hops:
- Database migration version and expected duration:
- Required disk headroom/downtime:
- Derived-data reprocessing and expected queue impact:
- Android/server compatibility window:
- Configuration additions, removals, or renames:

Link [Upgrades](upgrades.md). State whether mixed old/new server instances are
allowed.

## Rollback limits

State explicitly whether the schema remains backward-compatible. If container
rollback is unsafe, say that rollback requires restoring the verified
pre-upgrade backup into a fresh database, reapplying deletions, and accounting
for post-backup writes. Link [Backup and restore](backup-restore.md).

## Validation

Link the completed physical-device/release record and summarize:

- device/OS/flavor matrix;
- 24-hour stationary, walking, commute, offline, and poor-signal results;
- walking-versus-not fixture threshold and achieved precision/recall;
- authorization, revocation, export, and deletion checks;
- backup -> restore -> upgrade evidence; and
- dependency, container, token, log, and artifact scans.
- OpenAPI lint and the API background-worker E2E result;
- GMS/OSS debug and release-candidate build/checksum result; and
- physical-device/OEM/battery and Play-policy evidence that automation cannot
  produce.

Use only synthetic or consented/redacted evidence.

## Known issues

| Issue | Impact | Workaround/status |
| --- | --- | --- |
| | | |

## Contributors and provenance

Credit contributors and list new adapted/generated/external material with links
to [the provenance register](provenance.md). Do not claim unlicensed source as
an influence that was copied or adapted.
