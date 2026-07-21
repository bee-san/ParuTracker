# ParuTracker physical-device release validation: VERSION

Copy this file to `docs/release-validation/<version>.md` for a release
candidate. Use synthetic routes/accounts or participants who gave explicit,
documented consent. Never commit real coordinates, names, tokens, server URLs,
or identifiable screenshots.

**Release decision:** NOT VALIDATED

The decision may become `PASS` only when all required scenarios have physical
device evidence and blocking defects are resolved. Emulator-only evidence does
not satisfy this gate. A pass means the tested release met these checks; it is
not a safety or uninterrupted-tracking guarantee.

Publishing runs `tools/check-release-evidence.sh VERSION`. A completed
versioned copy must have no blank table cells or `TBD`/`TODO` markers, at least
two distinct artifact/image SHA-256 values, all four named sign-offs marked
`PASS` or `APPROVED`, and both decision lines exactly `PASS`. Use `N/A` only
with a reviewed reason and residual-risk disposition. Do not fabricate
physical-device, OEM, battery, screenshot, or policy evidence to satisfy the
mechanical gate.

<!-- markdownlint-disable MD013 -->

## Build and environment

| Field | Value |
| --- | --- |
| Candidate version/commit | |
| Server image digest | |
| API/schema/algorithm versions | |
| GMS artifact checksum/signature | |
| OSS artifact checksum/signature | |
| GMS/OSS debug and unsigned RC checksums | |
| Build provenance and SBOM links | |
| PostgreSQL/PostGIS versions | |
| Ingress type (HTTPS/Tailscale) | |
| Test dates and UTC offset(s) | |
| Test owner/reviewer | |

## Device matrix

Include Pixel/AOSP, at least one Samsung, and Xiaomi or OnePlus where feasible.
Cover Android 9, 11, 13, and latest stable across the matrix. Record unavailable
coverage as a release risk, not a pass.

| ID | Manufacturer/model | Android/build | Flavor | Play services | Battery policy/defaults | Network | Result |
| --- | --- | --- | --- | --- | --- | --- | --- |
| D1 | | | gms/oss | | | | |
| D2 | | | gms/oss | | | | |
| D3 | | | gms/oss | | | | |
| D4 | | | gms/oss | | | | |

## Permission and consent checks

| Check | Device(s) | Evidence/result |
| --- | --- | --- |
| Server identity/operator shown before enrollment | | |
| Foreground location first; approximate path works | | |
| Prominent background disclosure before settings action | | |
| Notification and activity permission requested separately | | |
| Denial leaves view-only app usable | | |
| Tracking starts only from visible user action | | |
| Persistent notification has working Pause/Open | | |
| Tracking and circle sharing are independent and default off | | |
| Sharing pause immediately stops authorized live/history reads | | |
| No admin path silently starts or forces sharing | | |
| Force-stop limitation is visible in diagnostics | | |

## Lifecycle and recovery

For each row record observation count before/after, queue maximum, accepted,
duplicate/rejected counts, missing intervals, recovery time, and defect link.

| Scenario | Device(s) | Duration | Result/evidence |
| --- | --- | --- | --- |
| Screen off and app UI dismissed | | | |
| App process death, then platform/user-permitted recovery | | | |
| Device reboot with prior opt-in | | | |
| Explicit Android force-stop, then user relaunch | | | |
| Server/network offline backlog and reconnect | | | |
| Process death between upload response and local acknowledgement | | | |
| Location permission revoked while tracking | | | |
| Notification permission/state change | | | |
| Provider disabled and restored | | | |
| Approximate-only location | | | |
| Poor GPS/indoor conditions | | | |
| App upgrade with queued observations | | | |
| Device token revoked | | | |

## Twenty-four-hour field scenarios

Run representative stationary, walking, commuting, offline, and poor-signal
periods. Record charging separately and compare battery from the OS battery
screen using the same measurement convention.

| Scenario/device | Start/end | Battery start/end/delta | Samples | Longest unexplained gap | Max queue/recovery | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| Stationary | | | | | | |
| Walking | | | | | | |
| Commute/mixed modes | | | | | | |
| Extended offline | | | | | | |
| Poor signal | | | | | | |

State acceptance thresholds used for battery delta, unexplained gaps, duplicate
or lost acknowledged samples, and queue recovery. Link the approved thresholds
to algorithm/sampling version; do not invent them after observing results.

## OEM behavior

| Device | Default behavior | OEM intervention tested | User-facing guidance needed | Residual limitation |
| --- | --- | --- | --- | --- |
| | | | | |

Do not instruct users to disable battery protections unless a diagnosed symptom
requires it. Record exact OS/OEM labels because settings vary by version.

## Data and algorithm checks

| Check | Result/evidence |
| --- | --- |
| Offline 30-minute walk uploads once and forms one plausible journey | |
| Walking-versus-not precision/recall meets predeclared fixture threshold | |
| Uncertain activity remains unknown/low confidence | |
| Mixed walk/vehicle segments can be corrected and correction survives rebuild | |
| Repeated stay suggests one place; manual name survives rebuild | |
| Timezone, DST, and midnight timeline behavior | |
| Replayed 500-sample batch causes no count/timeline change | |
| Two devices/out-of-order upload converges deterministically | |
| Stale marker is visibly stale/lost, never presented as current | |
| Export validity and range/full deletion with derived rebuild | |

## Security and operations

| Check | Result/evidence |
| --- | --- |
| Authorization matrix, including direct-object and WebSocket paths | |
| Invitation/device revocation | |
| OpenAPI and background-worker E2E (derive/export/delete/pause) | |
| Token, coordinate, log, metric, and artifact scan | |
| Dependency/container scan and unresolved findings | |
| Fresh Compose install; DB not host-exposed | |
| Graceful restart and queue catch-up | |
| Backup -> fresh restore -> count/checksum comparison | |
| Restored deletion replay | |
| Previous release -> candidate upgrade and interrupted-migration exercise | |
| Image/artifact signature, checksum, SBOM, provenance | |

## Play and privacy release record

| Artifact | URL/reference and reviewer |
| --- | --- |
| Published privacy policy | |
| In-app prominent disclosure screenshot | |
| Disclosure/permission demonstration video | |
| Background location declaration | |
| Foreground service declaration | |
| Data Safety answers and SDK inventory | |
| `gms` manifest inspection | |
| `oss` manifest and GMS-absence inspection | |
| Play review status (do not assume approval) | |

Screenshots committed to the repository must use synthetic/redacted data and
must not expose QR codes, tokens, URLs, names, or coordinates.

## Defects and deviations

| ID | Severity | Scenario/device | Disposition | Release impact |
| --- | --- | --- | --- | --- |
| | | | | |

## Sign-off

- Android owner: `[name/date/result]`
- Server/operations owner: `[name/date/result]`
- Privacy/security reviewer: `[name/date/result]`
- Release owner: `[name/date/result]`

**Final decision:** NOT VALIDATED

**Known limitations and no-safety statement:** ParuTracker is not an emergency
service, crash detector, or personal safety monitor. Android, sensors, battery,
network, and server behavior can produce delayed, inaccurate, or missing
location. Record release-specific limitations here:

- TBD

<!-- markdownlint-enable MD013 -->
