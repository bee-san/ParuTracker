# Privacy and consent

ParuTracker processes precise location, movement patterns, inferred visits and
places, device metadata, circle relationships, and optional activity/battery
evidence. This can reveal homes, workplaces, routines, health or religious
visits, relationships, and absences. Operate it only with informed, revocable
consent and applicable legal authority.

This document describes product requirements, not legal advice. Each operator
is responsible for a privacy notice, lawful operation, retention choices, and
special rules that may apply to employees, tenants, children, or vulnerable
people. Do not deploy for covert, compulsory, or retaliatory monitoring.

## Roles and trust

The Android user chooses a self-hosted ParuTracker server. That server's
operator controls the application host, database, ingress, and backups and can
read stored coordinates. Other circle members see only data allowed by product
authorization, but the operator is a stronger trust role than a circle admin.

Configured third parties may include Google Play services in the `gms` flavor,
a map-tile provider, reverse geocoder, DNS/ingress provider, Tailscale, and
backup storage. The operator must document which are active and what requests
they receive.

ParuTracker does not provide end-to-end coordinate encryption because the
server computes PostGIS analytics.

## Separate choices

Consent is granular and defaults off:

1. **Enrollment** connects a device to a named server and identifies its
   operator before credentials are exchanged.
2. **Tracking** starts only after a visible user action. A persistent Android
   notification exposes Pause.
3. **Background location** receives a prominent explanation and is requested
   only after foreground tracking has been demonstrated.
4. **Activity recognition** is optional and requested separately. Refusal
   leaves activity unknown or server-inferred.
5. **Circle membership** does not enable sharing.
6. **Sharing** is an explicit opt-in with visible recipients and scope. Pause
   is one action and no administrator can silently override it.
7. **Optional providers** such as reverse geocoding are operator-configured;
   manual place naming works without them.

Viewing remains available when tracking permissions are denied. Approximate
location is supported with clearly degraded precision.

## Collection and use

The device may collect latitude/longitude, capture time, accuracy, altitude,
speed, bearing, provider/mock indicators, optional activity evidence, battery
state, and device/app version. The server uses these to sync offline history,
show authorized latest locations, derive journeys/activity/visits/places,
assemble a timeline, diagnose delivery, and fulfill export/deletion.

Do not use user histories for advertising, sale, unrelated profiling, or model
training. A new purpose requires a documented design and fresh consent rather
than expansion through generic terms.

## Visibility and withdrawal

Live markers show age and accuracy and become stale/lost rather than appearing
current indefinitely. Historical access is bounded by circle authorization and
`sharing_started_at`. Leaving a circle or pausing sharing stops new authorized
reads immediately; caches and WebSocket publications must honor the change.

Stopping sharing does not delete the user's own server history. Stopping
tracking prevents new capture but does not erase queued or stored history.
These effects must be stated at the control, not hidden in policy text.

## Retention, export, and deletion

Operators publish raw-history, derived-history, audit, export-artifact, log, and
backup retention periods. Defaults should minimize retention without silently
discarding expected history.

Users can export owned raw and derived data in documented JSON, GeoJSON, and
GPX forms. They can preview and request time-range, device, location-history,
or full-account deletion. Deleting source data deletes/rebuilds affected
derived data. Export artifacts expire and remain owner-authorized.

Deletion does not modify existing backups. The UI and operator notice state the
backup retention window and that deleted records may remain inaccessible in
rotating backups until expiry. After a disaster restore, operators must reapply
deletions recorded after the backup before reopening access.

## Data minimization

- Store only token hashes server-side and device token material in
  Keystore-backed storage.
- Never put coordinates, paths, tokens, or invitation codes in application
  logs, metrics labels, audit metadata, analytics, crash reports, or support
  bundles.
- Bound metadata, API ranges, upload sizes, and export lifetime.
- Reverse-geocode place centers, not every sample, and cache results.
- Keep the database private and encrypt restricted backups.

## Children and power imbalance

ParuTracker does not define guardian consent or age-verification rules. Before
including minors, workers, dependents, or anyone subject to coercion, obtain
qualified legal/ethical review for the relevant jurisdiction. Product access
must never be conditioned on hidden tracking, and pausing must not trigger
product retaliation. If valid, freely given consent is not possible, do not use
ParuTracker for that relationship.

## Incident and account response

A lost device or leaked token is revoked immediately. A leaked invitation is
revoked and replaced. Suspected operator, host, backup, or circle-member access
is handled as a location-data incident: contain access, preserve
coordinate-free evidence, assess affected periods and people, rotate secrets,
and provide legally required notice.

## No safety guarantee

ParuTracker is not an emergency service, personal safety monitor, crash
detector, or proof of a person's condition or presence. Location may be wrong,
late, or absent. Never delay contacting emergency services or use ParuTracker
as the sole basis for a safety decision.
