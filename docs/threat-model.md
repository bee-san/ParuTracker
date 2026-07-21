# Threat model

## Scope

This model covers the Android app, API/WebSocket service, PostgreSQL/PostGIS,
container deployment, ingress, configured map/geocoder services, and backups.
Protected assets include precise location/history, inferred places and
activities, identity/circle relationships, device and invitation credentials,
exports, consent state, and correction/deletion integrity.

The server operator is trusted to administer the service and is technically
able to read data. ParuTracker limits accidental exposure and circle-member
abuse; it cannot cryptographically prevent a malicious operator from reading
plaintext coordinates.

## Actors

- A legitimate user or circle member.
- A coercive or compromised circle member.
- A person holding a lost/unlocked phone or copied device token.
- An Internet or local-network attacker.
- A compromised tailnet member.
- A malicious or compromised operator/host administrator.
- A third-party map, geocoder, ingress, or backup provider.
- A buggy client replaying, reordering, or flooding input.

## Threats and required controls

<!-- markdownlint-disable MD013 -->

| Threat | Controls | Residual risk |
| --- | --- | --- |
| Lost phone or stolen token | Keystore-backed device credential, server-side hash, independent device revocation, no tokens in logs | An unlocked/compromised device can act until revocation |
| Forged user or object ID | Derive actor from token; scope every query and mutation; cross-user negative tests | Authorization defects remain high impact |
| Coercive member or stale membership | Sharing off by default, one-tap pause, boundary time, leave/revoke, authorize each WebSocket publication | A viewer can retain data already seen |
| Hidden/admin-forced sharing | No product override; visible notification and sharing state; audit consent changes | Host operator can alter code/database |
| Leaked invitation/enrollment code | Hash at rest, short expiry, one-use/use cap, immediate revocation, no URL/log leakage | Recipient may redeem before revocation |
| Replay/duplicate upload | Client UUID idempotency, device sequence checks, transaction boundaries | A valid token can submit fabricated new IDs |
| Malformed/flooded input | Body/batch/range limits, finite-value validation, rate limits, bounded queues and WebSocket buffers | Household DoS remains possible |
| Public API or database exposure | No DB host port, HTTPS/private ingress guidance, app auth even on tailnet, readiness without secrets | Operator networking errors |
| Plain HTTP interception | Default HTTPS/Tailscale encryption; explicit narrow insecure-HTTP opt-in and warning | Misconfigured tailnet or local network |
| Sensitive logs/metrics/audits | Structured redaction; no coordinates, secrets, or user/location labels; token/log scans | Dependencies or proxies may log requests |
| Backup/export disclosure | Restricted encrypted storage, checksums, retention, owner-authorized expiring exports, restore drills | Operator/storage provider can access copies |
| Supply-chain compromise | Pinned releases/images, SBOM/provenance, signature/checksum verification, dependency/container scans | Build and upstream compromise |
| Derivation manipulation | Immutable source, algorithm versions, deterministic rebuilds, separate manual overlays | Sensors and authenticated clients can lie |
| Deletion bypass | Authorized preview/job, cascade and rebuild, backup-retention disclosure, reapply deletions after restore | Data remains in backups until expiry |
| Provider privacy leak | Configurable/optional providers, geocode place centers only, attribution and rate limit | Tile/geocoder requests reveal IP/areas |

<!-- markdownlint-enable MD013 -->

## Authorization matrix

Every location, latest, timeline, track, segment, visit, place, export, and
WebSocket path is tested against:

- owner on an active device;
- authorized circle member while sharing is enabled;
- member after sharing pause;
- former member;
- unrelated authenticated user;
- revoked device;
- unauthenticated caller; and
- expired or already-used invitation/enrollment credential.

Tests include list, direct-object lookup, pagination cursor, cache, export
download, and WebSocket reconnect paths. A list denial with a direct-object
leak is still a failure.

## Privacy abuse cases

Product review must attempt stalking and coercion scenarios, not only network
attacks:

- Can an admin enable sharing without the person?
- Can tracking restart after a user pause without a new permitted action?
- Does a viewer retain live updates after pause, leave, or revocation?
- Does historical access include time before explicit sharing?
- Can stale data look current?
- Can a place label such as Home or School be silently inferred and exposed?
- Can logs, diagnostics, screenshots, exports, or backups bypass normal scope?

Any positive answer blocks release unless it is the documented operator trust
boundary and is presented honestly.

## Deferred protections

End-to-end coordinate encryption, hardware-backed attestation, certificate
pinning, enterprise SSO, and sophisticated fraud detection are deferred. Their
absence must not be obscured by marketing claims.

## Validation evidence

Before each release, attach authorization results, token/log scans, dependency
and image scan summaries, revocation tests, restore/deletion review, and consent
UX review to the release-validation record. Do not include production data.

## No safety guarantee

This model addresses confidentiality, integrity, consent, and availability
risks; it does not make ParuTracker a safety system. A secure service can still
show inaccurate, delayed, or missing location.
