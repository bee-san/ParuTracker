# Architecture

## Goals and boundaries

ParuTracker is a self-hosted Android location-history and consent-based sharing
system for small groups. It must remain useful while a phone or server is
offline, preserve source observations, expose uncertainty, and let every member
pause tracking and sharing independently.

It does not provide crash detection, emergency dispatch, covert tracking,
guaranteed delivery, or guaranteed location accuracy. The server performs
geospatial analysis and therefore sees plaintext coordinates.

## Components

```text
Android app
  user-started location foreground service
    location engine (GMS or Android platform)
    optional activity engine
    Room observation outbox
  WorkManager batch upload -------- HTTPS/private ingress --------+
  Compose UI <---------------- REST + foreground WebSocket -------+
                                                                  |
Go application                                                   |
  enrollment, device auth, circles, consent, API, WebSocket <-----+
  idempotent ingestion and PostgreSQL-backed derivation jobs
             |
             v
PostgreSQL/PostGIS
  identity, sharing state, raw observations, derived history,
  corrections, job queue, and coordinate-free audit events
```

The release deployment has one application container and one PostGIS
container. The Go process serves REST and WebSocket traffic and runs durable
jobs. This avoids a Redis dependency for a household-scale installation.

## Android

Shared modules define `LocationEngine` and `ActivityEngine` contracts:

- `gms` uses Fused Location Provider and, when separately authorized, Google
  Activity Recognition.
- `oss` uses Android `LocationManager` and records activity as unknown unless
  the server can infer it.

The user starts a location foreground service from visible UI. It posts a
persistent notification with Pause and Open actions before collecting. Each
accepted observation is committed to Room before network I/O. A unique
WorkManager job uploads batches, records partial rejection, and removes rows
only after server acknowledgement. A force-stopped Android app cannot restart
itself until the user launches or interacts with it.

The viewing UI reads bounded REST resources. A WebSocket exists only while a
live map is foregrounded; it is not kept alive by the tracking service.

## Server request paths

### Enrollment and authentication

An operator or authorized user creates a short-lived, one-use enrollment code.
The Android app exchanges it for a random device bearer token. Only a token
hash and lookup prefix are stored server-side; token material belongs in
Android Keystore-backed storage. Every request derives its user and device
identity from that credential.

### Observation ingestion

1. Authenticate the device and apply body/rate limits.
2. Validate each sample independently and insert valid rows in one transaction.
3. Treat a repeated client sample ID as successful duplication.
4. Commit before updating latest-location views, publishing WebSocket events,
   or enqueuing/coalescing derivation work.
5. Return accepted, duplicate, and rejected IDs. Only accepted or duplicate
   acknowledgement lets Android clear its outbox row.

### Derivation and history

Jobs mark anomalies and derive tracks, activity segments, visits, and places.
Late data reprocesses a bounded overlap window. Derived rows include an
algorithm version. Manual corrections are stored separately and overlaid after
rebuild. Timeline reads interleave visits and journeys in the requested
member's local day.

### Sharing and live updates

Tracking and circle sharing are independent. A member is visible only when
their sharing state authorizes the viewer, and history begins at the recorded
sharing boundary unless explicitly granted otherwise. Authorization is checked
when a WebSocket connects and for every publication. A pause takes effect for
new live and historical reads immediately.

## Trust boundaries

- **Device boundary:** another app, a lost unlocked phone, malware, or copied
  token can impersonate a device until revocation.
- **Network boundary:** TLS or a correctly configured encrypted tailnet protects
  transport. Application authentication remains mandatory.
- **Application boundary:** all object and query access is scoped by the
  authenticated user/circle relationship; request bodies never establish
  identity.
- **Operator boundary:** the operator and anyone controlling the host,
  database, reverse proxy, or backups can access location history.
- **Provider boundary:** the configured map tile, reverse-geocoding, Google
  Play services, DNS, and ingress providers receive data according to each
  request and their own policies.

See [Threat model](threat-model.md) for abuse cases and mitigations.

## Availability and scaling

The design target is 1–20 people, multiple devices each, and at least ten
million observations per installation. API windows, upload batches, WebSocket
buffers, and simplification output are bounded. Index before partitioning;
monthly partitioning is deferred until measurements justify its operational
cost.

Readiness checks database connectivity and migration compatibility. Liveness
only checks the process. Graceful shutdown stops accepting requests, drains
bounded in-flight work, and leaves durable jobs available for restart.

## Network topology

ParuTracker binds an HTTP port. An operator may terminate HTTPS with an
existing reverse proxy or publish it using Tailscale Serve/MagicDNS. Tailscale
is not embedded, and the application container never needs a tailnet auth key.
The database is not host-published by default.

## Related decisions

- [ADR 0001: native Android, Go, and PostGIS](adr/0001-native-android-go-postgis.md)
- [ADR 0002: raw and derived data](adr/0002-raw-derived-data.md)
- [ADR 0003: AGPL-3.0-or-later](adr/0003-license.md)
