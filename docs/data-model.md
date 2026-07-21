# Data model

This document is the persistence contract. Migration files are authoritative
once implemented. Identifiers are UUIDv7 where practical, timestamps are UTC
`timestamptz`, and units are encoded in column names.

## Conventions

- Coordinates use WGS 84 (`SRID 4326`).
- Points used for distance queries are
  `geography(Point,4326)`; paths are `geometry(LineString,4326)`.
- Durations are integer seconds, distances/radii/accuracy are metres, speed is
  metres per second, and bearings are degrees.
- Client capture time and server receipt time are separate.
- JSON metadata is bounded and must not replace fields needed for constraints,
  authorization, or indexes.
- Raw coordinates and secrets never belong in audit-event metadata.

## Identity and consent

<!-- markdownlint-disable MD013 -->

| Table | Important fields and purpose |
| --- | --- |
| `users` | `id`, `display_name`, `created_at`, `disabled_at` |
| `devices` | User owner, name/platform, `token_hash`, non-secret `token_prefix`, heartbeat, version, revocation |
| `enrollment_codes` | Hashed one-use code, intended user, creator, expiry and use time |
| `circles` | Name, creator, creation time |
| `circle_memberships` | Circle/user key, role, `sharing_enabled`, `sharing_started_at`, join/leave times |
| `circle_invitations` | Hashed token, expiry, use cap/count, creator |

<!-- markdownlint-enable MD013 -->

A device token authenticates one device and implies its user. A request body
cannot select a different acting user. Membership does not imply sharing.
Enabling sharing creates a visible boundary; pausing does not grant an
administrator continued access.

## Raw observations

`location_samples` contains:

- Client-generated `id`, `user_id`, `device_id`, `sequence_number`.
- `captured_at`, `received_at`, `client_timezone`.
- `position geography(Point,4326)`.
- Optional `accuracy_m`, `altitude_m`, `vertical_accuracy_m`, `speed_mps`,
  `bearing_deg`, and `bearing_accuracy_deg`.
- Optional `activity_type`, `activity_confidence`, and `activity_source`.
- Optional battery percentage/charging state, mock flag, and provider.
- Bounded `metadata`, `anomaly_reason`, `excluded_from_derivation`, and
  `created_at`.

The primary idempotency key is the sample ID. `(device_id, sequence_number)`
detects device replay or bugs but does not let the server rewrite a previous
sample. Coordinates and `captured_at` are immutable after insertion.

Required indexes include `(user_id, captured_at, id)`,
`(device_id, sequence_number)`, a GiST position index, and a measured partial
index for pending/non-excluded processing. Start without partitions.

## Derived history

<!-- markdownlint-disable MD013 -->

| Table | Purpose |
| --- | --- |
| `tracks` | Canonical time-bounded journey with path, distance, duration, dominant activity, confidence, and algorithm version |
| `track_segments` | Ordered portions with activity, source, confidence, manual-overlay state, and algorithm version |
| `track_samples` | Optional explainability/order join; add only if range joins are inadequate |
| `visits` | Suggested/confirmed/declined stay, optional place link, center/radius, confidence, snapshot, and algorithm version |
| `visit_samples` | Source samples supporting a visit and safe rebuilds |
| `places` | User-owned recurring center/radius, manual or geocoded name/category, provider payload, and visit statistics |
| `derivation_watermarks` | Per-user pipeline progress and algorithm version |

<!-- markdownlint-enable MD013 -->

Track lines require at least two points. Singleton observations remain
available but are not journeys. A place is reusable user-owned metadata; a
visit is a time-bounded event and keeps a name snapshot for explainability.

## Manual state

`activity_corrections` records the user, target segment, corrected activity,
and creation time. Place names/categories/radii have a manual edit timestamp.
Visit status and edits distinguish manual from algorithm state.

Reprocessing may replace derived rows but must remap or overlay manual state.
It must never overwrite a manual place name/category/radius or resurrect a
manually declined visit as confirmed.

## Audit events

`audit_events` records actor user/device, action, subject type/id, bounded
non-location metadata, and time. Expected actions include enrollment, token
revocation, invitation lifecycle, membership changes, sharing changes,
corrections, exports, deletion requests, and deletion completion.

Audit data is not a covert location history. Do not include coordinates, path
geometry, tokens, codes, or full request bodies.

## Invariants

1. Duplicate sample IDs succeed without duplicate source or derivation work.
2. A member reads another member only through an active authorized circle
   relationship and from the applicable sharing boundary.
3. Source anomalies are marked and explained, not silently deleted.
4. Derived data names its algorithm version and is deterministic for the same
   source/configuration/manual state.
5. Manual edits survive rebuild.
6. Raw deletion invalidates and rebuilds every overlapping derived object.
7. A requested local day handles time zones, DST, and midnight-spanning tracks
   without changing canonical UTC records.
8. Disabled users, revoked devices, former members, and expired invitations
   cannot gain access through stale caches or WebSockets.

## Deletion and backups

Range deletion previews affected source and derived counts, then removes source
rows transactionally or through an authorized durable job and rebuilds overlap
windows. Device deletion and account deletion have explicit scope. Export jobs
are owner-authorized, expire, and produce JSON, GeoJSON, or GPX.

Deletion from the live database does not rewrite existing backups. Operators
must disclose backup retention and prevent deleted data from being restored
into production except for a documented disaster recovery followed by
reapplying deletions.
