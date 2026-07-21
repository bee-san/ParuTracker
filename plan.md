# Self-Hosted Life360 Alternative Implementation Plan

> **For Hermes:** Use subagent-driven-development skill to implement this plan task-by-task.

**Goal:** Build an open-source, consent-first location-sharing system with a modern native Android app and an easy self-hosted Docker deployment that records paths, identifies walking versus other movement, learns reusable places, and presents a chronological place/journey timeline.

**Architecture:** A Kotlin/Jetpack Compose Android app records location and activity observations into a Room-backed offline queue while an explicitly enabled location foreground service is running. A lightweight Go server ingests idempotent batches, stores raw observations and derived geospatial objects in PostgreSQL/PostGIS, and runs incremental jobs for anomaly filtering, track segmentation, activity fusion, stay-point detection, place clustering, and timeline assembly. The Android app reads timeline and map data over a versioned REST API and receives foreground live updates over WebSocket.

**Tech Stack:** Kotlin, Jetpack Compose/Material 3, Coroutines/Flow, Hilt, Room, DataStore, WorkManager, OkHttp/Retrofit, Kotlin Serialization, MapLibre Native; Go, chi, pgx, sqlc, goose, River (PostgreSQL-backed jobs), PostgreSQL/PostGIS, OpenAPI; Docker BuildKit/Compose, GitHub Actions, Testcontainers, JUnit/MockWebServer/Compose UI tests.

---

## 1. Executive decisions

1. **Build a clean, native Android client rather than forking Heimdall.** Heimdall is a React Native/Expo peer-to-peer proximity app, not a background history recorder, and the repository has no declared license. Its UX patterns are useful research, but its code must not be copied without permission.
2. **Use Dawarich as an architectural reference, not as the product foundation.** Dawarich has excellent PostGIS, visits, tracks, timeline, imports, and Docker patterns, but it is a large Rails web application aimed primarily at personal history. A smaller API-first service is a better match for a native family-location product.
3. **Preserve raw observations; derive everything else.** Tracks, activity modes, visits, and places must be reproducible when algorithms or thresholds change. Derived rows carry an `algorithm_version` and can be rebuilt.
4. **Prefer client activity evidence, then server inference.** Google Activity Recognition (when available) is stronger than speed-only classification. The server fuses client classifications, GPS speed, distance/time speed, and continuity. It must expose confidence and permit correction instead of pretending certainty.
5. **Use a foreground service for continuous capture.** WorkManager is for queued upload, recovery, and maintenance—not for continuous location collection.
6. **Use PostgreSQL/PostGIS and a PostgreSQL-backed job queue.** This avoids Redis and keeps a household deployment to one application container plus one database container.
7. **Support Tailscale without embedding it.** The server simply binds an HTTP port. The operator may expose it through Tailscale Serve/MagicDNS or a reverse proxy. No Tailscale sidecar or account dependency is required.
8. **Keep minimum responsible security even on a tailnet.** Per-device credentials, consent-based sharing, secure token storage, revocation, scoped data access, and export/delete are required. Tailscale reduces network exposure; it does not prevent an accidentally exposed port, compromised tailnet member, lost phone, or abusive circle member.
9. **Make Google dependencies replaceable.** Ship `gms` and `oss` Android flavors. The GMS flavor uses Fused Location Provider and Activity Recognition; the OSS flavor uses platform location and server-side motion inference. Maps use MapLibre with a configurable tile style.
10. **Recommend AGPL-3.0-or-later for the server/monorepo.** Dawarich is AGPLv3. If any Dawarich code is adapted, AGPL compatibility and source-offer obligations apply. If the implementation remains clean-room, Apache-2.0 is also possible; make the license decision before accepting code contributions.

## 2. Assumptions and decision gates

The plan proceeds with these defaults so implementation does not block:

- Household scale: 1–20 people, several devices per person, and at least ten million observations per installation.
- Live current-location map **and** historical timeline are in scope.
- One user may belong to multiple circles, but the first UI optimizes for one household circle.
- Every member can pause sharing; there is no hidden administrator override.
- Android `minSdk` 28; `targetSdk` and `compileSdk` are pinned to the latest stable versions at project creation.
- The server is API-first. A full browser timeline is not MVP; a minimal operator CLI/API is.
- Reverse geocoding is optional and configurable. Manual place naming always works without Internet.
- Map tiles are not bundled. Operators configure a MapLibre style URL or tile provider and must follow its usage policy.
- Exact end-to-end encryption of coordinates is not MVP because it conflicts with server-side PostGIS analytics. Transport encryption plus database/host controls is the baseline.

Questions that materially change architecture, but need not block the first implementation:

1. Is Google Play distribution required, F-Droid required, or both? This controls the prominence of the `oss` flavor and Play background-location review work.
2. Should circles contain minors, and if so what guardian/consent rules are legally and ethically required in the target countries?
3. Is live location required when the viewer app is closed, or only while the viewer is open? The plan assumes the latter and avoids push notifications in MVP.
4. Should one device be able to track without a user account, or is every person a distinct account? The plan uses users plus separately revocable devices.
5. Is a browser UI required for non-Android household members? It is deferred here.
6. Is Tailscale mandatory, or should ordinary HTTPS/reverse-proxy deployment be first-class? The API supports both.
7. Should the default license be AGPL-3.0-or-later or permissive Apache-2.0? Decide before the first release.
8. What project name/package namespace should replace the placeholder `opencircle`?

## 3. Repository research and evidence

Research was performed against these exact revisions:

- Heimdall: `mizanxali/heimdall` at `194a389a64c3407b0d82a9bebd53d9619054c77a` (2026-07-19).
- Dawarich: `Freika/dawarich` at `5ea231d5977ee0465867315be8267c9f57c85064` (2026-07-19).

### 3.1 Heimdall findings

Useful patterns:

- `README.md` and `package.json` show React Native 0.83/Expo 55, Expo Router, TypeScript, Zustand, NativeWind, Reanimated, and an Offline Protocol mesh SDK.
- `src/hooks/useLocation.ts` polls a high-accuracy foreground location every two seconds and stores latitude, longitude, altitude, accuracy, heading, and timestamp.
- `src/hooks/useMeshPeer.ts` implements explicit pairing, accepts data only from the paired peer, exchanges JSON location payloads, tracks transport state, and distinguishes Bluetooth-disabled, startup failure, and recovery paths.
- `src/constants/mesh.ts` defines explicit freshness states: a 5-second stale threshold, a 15-second lost threshold, and a 12-second startup timeout.
- `src/utils/geo.ts`, `src/hooks/useBearing.ts`, and `src/components/find/*` separate geospatial math from animated presentation and visualize accuracy rather than hiding it.
- `src/constants/permissions.ts` models each permission as its own check/request/recovery step and handles Android API-level differences. This is an excellent permission-onboarding pattern.
- `src/app/(app)/session.tsx` reacts to app foregrounding and retries recoverable setup, while the UI uses nonblocking toasts and specific recovery cards.
- The repository includes no map, Room-like durable history, activity recognition, geofences, background location service, server sync, or timeline. It is foreground/session based.
- `app.json` asks for foreground fine location and nearby-device permissions but does not declare Android background location or a location foreground-service implementation.
- No test files were found. The package lock was inconsistent with `package.json` at the inspected revision, so `npm ci` could not serve as validation.
- No `LICENSE`/`COPYING` file or GitHub-declared license exists. The dependency `@offline-protocol/mesh-sdk` reports AGPL-3.0-only. Treat Heimdall source as all-rights-reserved unless the owner grants a license.

What to reuse conceptually: staged permission onboarding, explicit connection freshness, accuracy visualization, dev-mode simulation, haptic feedback, and distinct failure states.

What not to reuse directly: source code, two-second always-high-accuracy polling, in-memory-only state, anonymous string identity, or BLE pairing as the primary sharing model.

### 3.2 Dawarich findings

Useful patterns:

- `docker/docker-compose.yml` runs PostGIS 17, Redis, a Rails app, and Sidekiq with health checks, named volumes, log rotation, and household-oriented worker defaults.
- `db/schema.rb`, `app/models/point.rb`, `app/models/track.rb`, `app/models/track_segment.rb`, `app/models/visit.rb`, and `app/models/place.rb` separate raw points, tracks, per-track transportation segments, visits, and reusable places. `lonlat` is PostGIS geography with GiST indexes.
- `config/routes.rb` exposes versioned endpoints for points, tracks, timeline, places, visits, families, imports, health, and live ActionCable updates.
- `app/controllers/api_controller.rb` authenticates API requests with an API key or bearer token. This proves a simple tracker-facing API is practical, though this plan uses hashed per-device credentials rather than a user key in query parameters.
- `app/services/points/params.rb` normalizes GeoJSON-like observations including accuracy, battery, speed, altitude, course, device ID, Wi-Fi, and motion metadata.
- `app/services/points/create.rb` deduplicates and upserts observations in batches of 1,000, then schedules anomaly, track, visit, and live-broadcast work. This is the right ingestion/derivation separation.
- `app/services/points/anomaly_filter.rb` flags null-island, poor-accuracy, and impossible-speed points without deleting source data.
- `app/services/tracks/segmentation.rb` and `app/models/track.rb` segment ordered points using time/distance boundaries and use PostGIS `ST_Distance`; `app/services/tracks/build_path.rb` creates an SRID 4326 line string.
- `app/services/transportation_modes/movement_analyzer.rb` smooths speeds, detects boundaries, computes speed/acceleration, and merges adjacent same-mode segments. `mode_classifier.rb` has configurable mode ranges but also documents weak heuristics (for example bus detection always falls back), reinforcing the need for confidence and client evidence.
- `app/services/visits/stay_point_detector.rb` uses configurable radius/dwell/min-points/max-gap settings, a running centroid, a 1.5× drift cap, and brief-reentry merging.
- `app/services/visits/smart_detect.rb` batches large periods, locks per user, prefers the sweep detector, falls back to PostGIS DBSCAN, then creates scored suggestions.
- `app/services/visits/dbscan_clusterer.rb` demonstrates `ST_ClusterDBSCAN`, temporal gap splitting, and a stationary-speed guard, with query and candidate caps.
- `app/services/visits/place_finder.rb` reuses user places within 50 metres and prefers manual names. `app/services/reverse_geocoding/places/fetch_data.rb` caches provider metadata and supports Photon/Nominatim-style responses.
- `app/services/timeline/day_assembler.rb` interleaves visits and journeys by local day, handles tracks crossing midnight, includes daily summaries and bounds, and limits range size.
- `app/services/families/locations.rb` only exposes members who enabled sharing, returns latest points, and samples large history responses.
- `app/models/point.rb` broadcasts live user/family locations after persistence through ActionCable.
- Dawarich is licensed AGPLv3 (`LICENSE`). Copying or adapting it requires compliance. Architectural ideas and independently reimplemented algorithms are safer than source translation.

Known limitations to avoid:

- Do not reverse-geocode every raw sample; geocode places/stays and cache results.
- Do not expose long-lived API keys in URLs.
- Do not silently trust speed-only labels as ground truth.
- Do not let UI/backend unit mismatches disable segmentation; use typed units and tests.
- Do not mix visit duration minutes with track duration seconds; use seconds in storage and convert at presentation boundaries.
- Do not require Redis for a small household if PostgreSQL can durably queue work.

## 4. Product scope

### 4.1 MVP capabilities

- Enroll a self-hosted server by URL plus one-time code/QR.
- Create or join a circle via an expiring invitation.
- Explicitly enable/pause location recording and circle sharing.
- Record precise paths offline for days and upload later without duplication.
- Show each sharing member's latest location, accuracy radius, age/freshness, activity, and battery when supplied.
- Show a member/day map with colored journey lines and visit markers.
- Mark journey segments as stationary, walking, running, cycling, driving, or unknown with confidence and source.
- Detect stays, suggest recurring places, reverse-geocode when configured, and allow manual names/categories/radii such as Home, Work, or School.
- Interleave visits and journeys in a day timeline.
- Edit incorrect place/visit/activity results and retain manual overrides across reprocessing.
- Export personal observations/derived data as GeoJSON/GPX/JSON.
- Delete a time range, device, account, or all personal location data.
- Deploy with `docker compose up -d`, health checks, migrations, backup, and documented upgrades.

### 4.2 Explicit non-goals for MVP

- Crash detection, emergency dispatch, roadside assistance, SOS monitoring, or safety guarantees.
- Covert tracking, administrator-forced sharing, hidden background operation, or undeletable history.
- iOS app.
- Turn-by-turn navigation, route matching to roads, traffic, or ETA prediction.
- Global push notifications and geofence arrival alerts.
- End-to-end encrypted analytics.
- Bundled global map tiles or geocoder data.
- ML model training from user data.
- Full Dawarich import compatibility or Google Takeout import (add after native capture is stable).

### 4.3 Core UX flows

1. **Server enrollment:** URL → connection test → certificate/HTTP warning if relevant → one-time enrollment code/QR → device name → server metadata → token stored in Android Keystore.
2. **Permission onboarding:** explain value before requesting → while-in-use precise location → notifications → activity recognition (optional) → background location via system settings only after the foreground feature is demonstrated → battery optimization/OEM help as optional diagnostics.
3. **Start tracking:** explicit toggle → persistent notification with Pause action → immediate local sample → status screen showing last fix, accuracy, queue size, last sync, and battery mode.
4. **Circle sharing:** accept invitation → inspect members and sharing scope → opt in → visible sharing indicator → one-tap pause with clear effect.
5. **Live map:** marker age and accuracy visible; stale after a configurable threshold; never show an old marker as live.
6. **Timeline:** choose member/date → map and interleaved cards → tap journey for path/activity details → tap visit to name/confirm/reject/place-link.
7. **Place management:** recurring-location suggestion → set name/category/radius → optionally apply to prior/future visits → manual edits win over later geocoder/algorithm updates.
8. **Data control:** export progress and downloadable artifact → range deletion preview → explicit confirmation → derived-data rebuild → audit event.

## 5. System architecture

```text
Android app
  Capture foreground service
    ├─ location provider (GMS or platform)
    ├─ activity provider (GMS or inferred/none)
    └─ Room observation outbox
  Sync worker ── HTTPS/HTTP-over-tailnet ──> Go API
  Compose UI <── REST + foreground WebSocket ─────┘

Go application container
  ├─ REST/OpenAPI + WebSocket
  ├─ enrollment/auth/circle authorization
  ├─ idempotent ingestion
  ├─ River jobs in same process
  │   ├─ anomaly marking
  │   ├─ track + segment derivation
  │   ├─ activity fusion
  │   ├─ stay/visit detection
  │   └─ place clustering/geocoding
  └─ metrics/health/readiness
             │
             v
PostgreSQL 17 + PostGIS container
  raw samples + derived tables + job queue + audit log
```

### 5.1 Proposed monorepo layout

```text
/
├── LICENSE
├── README.md
├── CONTRIBUTING.md
├── SECURITY.md
├── CODE_OF_CONDUCT.md
├── Makefile
├── compose.yaml
├── .env.example
├── docs/
│   ├── architecture.md
│   ├── data-model.md
│   ├── algorithms.md
│   ├── privacy-and-consent.md
│   ├── android-background-location.md
│   ├── deployment.md
│   ├── backup-restore.md
│   ├── upgrades.md
│   └── adr/
├── api/openapi.yaml
├── server/
│   ├── cmd/opencircle/main.go
│   ├── internal/{auth,circles,devices,ingest,latest,timeline,tracks,visits,places,realtime}/
│   ├── internal/derive/{anomaly,track,activity,stay,place}/
│   ├── internal/platform/{config,db,httpserver,jobs,logging,metrics}/
│   ├── db/migrations/
│   ├── db/queries/
│   ├── testdata/
│   ├── Dockerfile
│   └── go.mod
├── android/
│   ├── app/
│   ├── build-logic/
│   ├── gradle/libs.versions.toml
│   ├── core/{common,model,database,network,designsystem,testing}/
│   ├── data/{auth,tracking,timeline,circles,places}/
│   ├── feature/{onboarding,tracking,map,timeline,places,circles,settings,diagnostics}/
│   ├── service/location/
│   ├── sync/
│   ├── location-api/
│   ├── location-gms/
│   └── location-platform/
├── tools/
│   ├── generate-openapi.sh
│   ├── seed-fixtures.go
│   └── verify-compose.sh
└── .github/workflows/{server.yml,android.yml,container.yml,e2e.yml,release.yml}
```

## 6. Data model

Use UUIDv7 primary identifiers where practical, UTC `timestamptz`, integer seconds/metres only where explicitly named, and PostGIS `geography(Point,4326)`/`geometry(LineString,4326)` with GiST indexes.

### Identity and sharing

- `users(id, display_name, created_at, disabled_at)`
- `devices(id, user_id, name, platform, token_hash, token_prefix, last_seen_at, revoked_at, app_version)`
- `enrollment_codes(id, code_hash, intended_user_id, expires_at, used_at, created_by)`
- `circles(id, name, created_by, created_at)`
- `circle_memberships(circle_id, user_id, role, sharing_enabled, sharing_started_at, joined_at, left_at)`
- `circle_invitations(id, circle_id, token_hash, expires_at, max_uses, use_count, created_by)`

### Raw observations

`location_samples`:

- `id` (client-generated UUID; idempotency key)
- `user_id`, `device_id`, `captured_at`, `received_at`
- `position geography(Point,4326)`
- `accuracy_m`, `altitude_m`, `vertical_accuracy_m`, `speed_mps`, `bearing_deg`, `bearing_accuracy_deg`
- `activity_type`, `activity_confidence`, `activity_source`
- `battery_percent`, `is_charging`, `is_mock`, `provider`
- `sequence_number`, `client_timezone`, `metadata jsonb`
- `anomaly_reason`, `excluded_from_derivation`, `created_at`

Indexes: `(user_id, captured_at, id)`, `(device_id, sequence_number)`, GiST on `position`, partial index on unprocessed/non-anomalous rows. Partition by month only after measurements show it is needed; do not begin with partition complexity.

### Derived objects

- `tracks(id, user_id, started_at, ended_at, path geometry(LineString,4326), distance_m, duration_s, dominant_activity, confidence, algorithm_version, updated_at)`
- `track_segments(id, track_id, started_at, ended_at, path, distance_m, duration_s, activity, confidence, source, manual_override, algorithm_version)`
- `track_samples(track_id, sample_id, ordinal)` only if direct range joins are insufficient; defer unless needed.
- `places(id, user_id, name, category, center geography(Point,4326), radius_m, source, geocoder_payload, visit_count, first_seen_at, last_seen_at, manually_edited_at)`
- `visits(id, user_id, place_id nullable, started_at, ended_at, duration_s, center, radius_m, status, confidence, name_snapshot, manual_override, algorithm_version)`
- `visit_samples(visit_id, sample_id)` for explainability and safe rebuilds.
- `activity_corrections(id, track_segment_id, corrected_activity, user_id, created_at)`
- `derivation_watermarks(user_id, pipeline, processed_through, algorithm_version)`
- `audit_events(id, actor_user_id, actor_device_id, action, subject_type, subject_id, metadata, created_at)`; never put raw coordinates in logs.

### Invariants

- The server never changes a client sample's `captured_at` or coordinates.
- Duplicate sample IDs return success without duplicating derived work.
- Manual place names, categories, activity corrections, and confirmed/declined visits survive reprocessing.
- A circle member can read another member's location only while that member's sharing is enabled and only from `sharing_started_at` onward unless explicitly granted otherwise.
- Deleting raw data deletes/rebuilds all affected derived data.
- Every timeline response is assembled in the requested member's configured timezone and handles DST and midnight-spanning journeys.

## 7. API contract

Define the complete contract in `api/openapi.yaml`; generate Go interfaces and Kotlin DTOs, but map generated DTOs into domain models at module boundaries.

### Enrollment/auth

- `POST /api/v1/enrollments/exchange` — `{code, device_name, platform, app_version}` → device bearer token and server capabilities.
- `POST /api/v1/devices/{id}/revoke`
- `GET /api/v1/me`
- `GET /api/v1/server-info` — version, supported API, feature flags, tile/geocoder configuration.

Enrollment codes are one-time, short-lived, hashed at rest, and printed/generated by `docker compose exec server opencircle admin enrollment create` or an authenticated admin endpoint.

### Ingestion

`POST /api/v1/samples:batch`

- Max 500 samples and a compressed body limit.
- Accept client UUID, sequence, captured timestamp, lat/lon, accuracy, speed, bearing, altitude, activity evidence, battery, provider, and mock flag.
- Validate finite/ranged numbers and reasonable timestamps.
- Upsert with `ON CONFLICT (id) DO NOTHING`.
- Return `{accepted_ids, duplicate_ids, rejected:[{id,code}], server_time, next_cursor}`.
- Partial validation errors do not reject valid samples.
- A successful response is the only signal that lets Android mark rows acknowledged.

### Circle/live reads

- `GET /api/v1/circles`
- `POST /api/v1/circles`, invitations, joins, leaves, and `PATCH .../sharing`
- `GET /api/v1/circles/{id}/members/latest` — latest authorized point, age, accuracy, activity, battery.
- `GET /api/v1/realtime?circle_id=...` — WebSocket; authorize at connection and on every publication.
- Messages carry `event_id`, `type`, `member_id`, `captured_at`, and payload. Clients deduplicate and reconnect with exponential backoff.

### History and corrections

- `GET /api/v1/users/{id}/timeline?date=YYYY-MM-DD&timezone=...`
- `GET /api/v1/users/{id}/tracks?from=&to=&cursor=&limit=`
- `GET /api/v1/tracks/{id}` and `/geojson?max_points=`
- `GET/POST/PATCH/DELETE /api/v1/places`
- `GET/PATCH /api/v1/visits/{id}` to confirm, decline, rename, or attach a place.
- `PATCH /api/v1/track-segments/{id}/activity`
- `POST /api/v1/exports`, `GET /exports/{id}`, and `DELETE /api/v1/me/location-data`.

Use cursor pagination by `(captured_at,id)`, conditional ETags for stable history reads, and bounded date ranges. Downsample map paths with PostGIS `ST_SimplifyPreserveTopology` or LTTB-like sampling while retaining endpoints.

## 8. Android architecture

### 8.1 Modules and responsibilities

- `location-api`: `LocationEngine`, `ActivityEngine`, request policies, common observation types.
- `location-gms`: Fused Location Provider and Activity Recognition Transition implementation.
- `location-platform`: `LocationManager` fallback and no-op/server-inferred activity source.
- `service/location`: foreground service, notification actions, boot/package replacement recovery, adaptive sampling state machine.
- `core:database`: Room entities/DAOs/migrations for observations, upload attempts, latest server state, and cached timeline.
- `sync`: unique WorkManager upload work, retry policy, batching, gzip, acknowledgement transaction.
- `core:network`: server-scoped OkHttp client, API DTOs, certificate errors, auth interceptor, WebSocket.
- `data:*`: repositories that merge Room/network into Flows.
- `feature:*`: Compose screens and ViewModels; no Android service logic in Composables.

### 8.2 Capture lifecycle

- User action starts `TrackingService` while app is foregrounded; declare `foregroundServiceType="location"` and required modern foreground-service permissions.
- Post a persistent notification immediately with Pause and Open actions. Notification text shows whether data is queued or synced.
- Request updates through the selected engine and persist every accepted observation to Room before attempting network I/O.
- Persist `tracking_enabled` and requested profile in DataStore. Restart after reboot only when the user opted in and platform rules permit; otherwise show a notification that tracking needs resumption.
- Do not keep a permanent WebSocket in the tracking service. Live viewing connects only while the map is foregrounded.
- WorkManager uploads under a unique work name with network constraints and backoff. It also repairs stranded queues after process death.
- Document the hard platform boundary: after the user force-stops the app, Android will not permit automatic recovery until the user launches/interacts with it again. The diagnostics and onboarding UI must state this plainly rather than promising uninterrupted tracking.
- Treat continuous/minimized location foreground-service operation as background-location use for Google Play policy planning even on OS versions or product modes that do not require `ACCESS_BACKGROUND_LOCATION`; minimizing the manifest permission set does not remove disclosure and review obligations.

### 8.3 Adaptive sampling defaults

All values are remotely configurable within safe limits and displayed in diagnostics:

- `BALANCED`: stationary 2–5 minutes/100 m; walking 20–30 seconds/15 m; vehicle 10–20 seconds/30 m.
- `HIGH_DETAIL`: walking 10 seconds/5–10 m; vehicle 5 seconds/15–25 m; auto-return to balanced after a configured period.
- Activity transition into motion requests a fresh fix; transition to still relaxes sampling after confirmation.
- Reject fixes with missing coordinates or non-finite values locally. Keep poor-accuracy and mock fixes with flags so the server can explain exclusions.
- Avoid wake locks except the minimum required by the location API/foreground service.

Validate these values on real devices; battery and OEM behavior, not theoretical precision, decide the final defaults.

### 8.4 Activity classification

- GMS flavor requests `ACTIVITY_RECOGNITION` separately and records `still`, `walking`, `running`, `on_bicycle`, `in_vehicle`, or `unknown` with confidence/source.
- OSS flavor records no fabricated label. The server infers from smoothed speed and acceleration and marks the source `server_inferred`.
- Server fusion priority: manual correction > sustained high-confidence client transition/activity > consistent GPS/provider speed classification > unknown.
- Require persistence/hysteresis before changing modes. Short contradictory observations do not split a journey.
- UI says “Likely walking” for medium confidence and exposes “Unknown” rather than forcing a label.

### 8.5 Permissions and policy

- Sequence requests; never show fine location, background location, notification, and activity dialogs at once.
- Explain background location before routing the user to Android settings on versions where “Allow all the time” is not in the runtime dialog.
- Support approximate-only permission with degraded behavior and a clear accuracy explanation.
- On denial, the rest of the app remains usable for viewing.
- Diagnostics reports exact/approximate permission, background permission, notification state, battery optimization state, provider/settings state, foreground service state, last fix, queue size, last successful sync, server reachability, and app/server versions.
- Prepare Play Console background-location and foreground-service declarations, a short demonstration video, privacy policy, in-app prominent disclosure, and Data Safety answers. Do not assume policy acceptance merely because the implementation works.
- Add OEM-specific help links only after detecting a symptom; never silently open settings or request exemption.

### 8.6 Map and timeline UI

- MapLibre Compose integration through a small wrapper to isolate SDK churn.
- Latest member markers show avatar/initial, activity, accuracy circle, timestamp, and stale/lost visual state.
- Historical paths are color-coded by activity segment. Unknown and low-confidence segments use neutral/dashed presentation.
- Timeline cards alternate Visit and Journey; each has local start/end, duration, place/activity, confidence/correction affordance, and map focus action.
- Cache recent days and latest circle state in Room for useful offline viewing.
- Cluster markers and request simplified paths based on zoom/window; never load an unbounded history into memory.

## 9. Server derivation algorithms

### 9.1 Ingestion and anomaly marking

1. Validate schema/ranges/body limits.
2. Insert valid raw samples idempotently in one transaction.
3. Update device heartbeat and publish a latest-location event only after commit.
4. Enqueue one deduplicated derive job per user/time window, coalescing bursts.
5. Mark, do not delete, samples that are `(0,0)`, exceed configurable accuracy (initially 100 m), have impossible timestamps, or form an impossible-speed sandwich.
6. Keep reasons and metrics. Raw samples remain available for correction/export unless the user deletes them.

### 9.2 Track segmentation

- Sort non-excluded samples by device and capture time.
- Begin a new track on a configurable time gap (initially 10 minutes), tracker/device switch, implausible jump, or explicit long visit boundary.
- Use typed metres/seconds. Add tests for every unit conversion.
- Build a line only for two or more points; singletons remain visible as samples but are not journeys.
- Compute geodesic distance with PostGIS geography. Preserve the original sample sequence; store simplified representations on demand/cache.
- Reprocess an overlap window around new data so late/offline uploads can merge/split neighboring tracks deterministically.

### 9.3 Activity fusion and track segments

- Median-smooth pairwise speed over a five-sample or time-bounded window.
- Initial fallback bands: stationary below roughly 0.5 m/s, walking approximately 0.5–2.2 m/s, running/cycling as ambiguous higher bands, driving at sustained vehicle speeds. Treat these as tunable heuristics, not facts.
- Fuse client evidence using confidence and temporal overlap. Require a minimum segment duration (initially 60 seconds) and hysteresis, then merge adjacent same-mode segments.
- Store source and confidence per segment. A manual correction creates a separate correction row and is overlaid on rebuild.
- Evaluate with labelled fixture tracks before promising cycling/driving distinctions. “Walking or not” is the primary MVP quality target.

### 9.4 Stay points and visits

Implement a deterministic sweep detector first, closely inspired by the independently understood pattern in Dawarich:

- Radius: initially 75 m.
- Minimum dwell: initially 10 minutes.
- Minimum points: 3.
- Maximum inter-sample gap: 15 minutes.
- Running centroid plus drift cap of 1.5× radius so slow walking cannot drag a stay indefinitely.
- Merge brief re-entry when gap and centroid distance are within thresholds.
- Exclude anomalous samples and movement with sustained speed above a stationary threshold.
- Emit `suggested` visits with confidence breakdown; users confirm/decline/edit.
- Run PostGIS DBSCAN over visit centers as an offline/periodic place-discovery step, not directly over all raw points. This is cheaper and semantically cleaner.

### 9.5 Frequent places and naming

- Match a visit to an existing user place when its center lies within the larger of the place radius or 50 m; rank manual exact-name/category matches before geocoder-created entries, then by distance.
- Create a frequent-place suggestion after at least three qualifying visits or a configurable dwell threshold.
- Reverse-geocode the place center once, cache provider response and attribution, and use a provider-specific global rate limiter.
- Default reverse geocoding to disabled unless an operator configures a Photon/Nominatim-compatible URL or another provider. Manual naming remains fully functional.
- Suggest semantic categories cautiously:
  - Home candidate: repeated overnight dwell across multiple days.
  - Work candidate: repeated weekday daytime dwell, excluding an already confirmed Home.
  - School is never silently inferred; present it only as a user-selectable category or low-confidence suggestion.
- A user-entered name/category/radius is authoritative and cannot be overwritten by later clustering/geocoding.

### 9.6 Timeline assembly

- Query visits and tracks overlapping one local day.
- Split presentation shares for journeys crossing midnight while keeping one canonical track.
- Interleave by effective local start time.
- Include summary distance, moving/stationary duration, and distinct confirmed places.
- Return map bounds and activity-colored segment references.
- Cap API windows, paginate long histories, and test DST spring/fall transitions.

## 10. Privacy, consent, and minimum security

This is location data; “private network” is not a sufficient security design. Keep the baseline small and auditable:

- Generate a random bootstrap admin secret on first start or require it through a Docker secret. Refuse known default secrets.
- Exchange short-lived one-time codes for random per-device bearer tokens. Store only token hashes server-side and token material in Android Keystore-backed storage.
- Never accept user identity from a request body when it can be derived from the token.
- Scope every query by authenticated user/circle authorization. Add cross-user negative tests for every endpoint.
- Allow immediate device token and invitation revocation.
- Sharing is off until explicitly enabled; pause is one tap and visible. Record sharing changes in the audit log.
- No administrator bypass that invisibly forces sharing. Server operators can access the database by definition; document this honestly.
- Support HTTPS directly or behind Tailscale Serve/reverse proxy. If plain HTTP over a tailnet is supported, require an explicit Android “Allow insecure HTTP” setting, scope Network Security Config narrowly, and show a persistent warning.
- Redact tokens, invitation codes, and coordinates from logs. Metrics use counts/latencies, not user IDs or locations.
- Validate uploads, bound request/range sizes, and apply modest per-device rate limits even in self-hosted mode.
- Pin images/dependencies in releases, run vulnerability scans, and publish a security contact/process.
- Export/delete are first-class. Document backups as copies of sensitive location history.
- Do not market the product as a safety guarantee or emergency service.

Threats explicitly covered: lost phone, leaked device token, malicious/compromised circle member, accidentally public Docker port, replayed uploads, forged user IDs, invitation leakage, oversized history queries, abusive operator, and sensitive logs/backups.

Deferred: E2EE coordinates, hardware-backed device attestation, certificate pinning, enterprise SSO, and sophisticated anomaly/fraud detection.

## 11. Docker and operations

### Compose services

- `server`: one non-root Go image running API, River workers, and migrations under an advisory lock; read-only root filesystem where practical; `/healthz`, `/readyz`, `/metrics`.
- `db`: pinned PostGIS image, health check, persistent volume, no host port by default.
- Optional `reverse-proxy` profile only for users who do not use Tailscale Serve/existing ingress.

Required configuration:

- `OPENCIRCLE_DATABASE_URL`
- `OPENCIRCLE_PUBLIC_URL`
- `OPENCIRCLE_LISTEN_ADDR=:8080`
- `OPENCIRCLE_BOOTSTRAP_ADMIN_SECRET_FILE`
- `OPENCIRCLE_LOG_LEVEL`
- optional map style URL, reverse-geocoder URL/user-agent/rate, retention settings, and metrics auth.

Operational requirements:

- Multi-stage, non-root, multi-arch (`amd64`, `arm64`) image with SBOM and provenance.
- Health check verifies process; readiness verifies database and migration compatibility.
- Graceful shutdown drains HTTP/WebSocket and jobs.
- Structured JSON logs with rotation delegated to Docker.
- Prometheus metrics: ingestion accepted/rejected/duplicate counts, queue depth/age, derivation latency/errors, WebSocket connections, DB pool, request latency/status.
- `opencircle admin backup` uses `pg_dump` with manifest/version/checksum; restore into a fresh database is tested in CI.
- Release notes call out migrations and rollback limits. No unattended `latest` updates; pin semantic versions.
- Tailscale guide shows MagicDNS/Tailscale Serve examples but never asks the container for a tailnet auth key.

## 12. Testing and validation strategy

### Server

- Unit tests for typed geospatial calculations, validation, state machines, authorization, and confidence fusion.
- Property tests: distance symmetry/non-negativity, stable idempotency, no overlapping derived segment order, reprocessing determinism, and manual-override preservation.
- Testcontainers PostGIS integration tests for migrations, GiST queries, `ST_Distance`, line generation, DBSCAN, pagination, and delete/rebuild cascades.
- Golden GPX/JSON fixtures: stationary GPS drift, walk, run, bike, car, mixed walk→car, tunnel gap, teleport outlier, duplicate/reordered uploads, poor accuracy indoors, two devices, midnight, timezone change, DST, and delayed multi-day upload.
- Authorization matrix tests for owner, sharing circle member, paused member, former member, stranger, revoked device, and expired invitation.
- WebSocket tests verify commit-before-publish, authorization, deduplication, stale markers, and reconnect.
- Fuzz batch JSON, timestamps, coordinates, pagination cursors, and GeoJSON output.
- Load/soak benchmark at the household target with at least ten million samples, bounded memory, and derive queue catch-up after a multi-day offline burst.

### Android

- JVM unit tests for sampling state machine, permission state reducer, DTO/domain mapping, queue acknowledgement, backoff, freshness, activity fusion display, and timeline grouping.
- Room migration tests and process-death tests: persist → kill → restart → upload → acknowledge without loss/duplication.
- MockWebServer contract tests generated/checked against `api/openapi.yaml`.
- Instrumented fake location/activity engines for service lifecycle, notification actions, permission revocation, approximate location, provider disabled, and app upgrade.
- Compose UI tests for onboarding, pause/resume, stale marker, offline timeline, place confirmation, and data deletion.
- Physical-device matrix: Pixel/AOSP plus at least Samsung and Xiaomi/OnePlus; Android 9, 11, 13, and latest stable where feasible.
- Battery field test over 24 hours for stationary, walking, commuting, offline, and poor-signal scenarios. Record sample count, queue size, missing periods, and battery delta.
- Play policy checklist and release APK/AAB verification: lint, unit/instrumented tests, package/version/min/target SDK, signature, SBOM, and reproducible artifact checksum.

### End-to-end acceptance scenarios

1. Phone records a 30-minute walk offline, reconnects, uploads once, and timeline shows one likely-walking journey with its path.
2. Phone stays at a location beyond dwell threshold on several days; server suggests one recurring place; user names it Work; future/past linked visits show Work and the name survives reprocessing.
3. User walks to a car and drives; timeline shows separate activity segments with confidence and lets the user correct an error.
4. Device replays the same 500 samples; counts and timeline do not change.
5. Two devices upload out of order; tracks are deterministic after overlap reprocessing.
6. Sharing member pauses; new location disappears from authorized live views immediately and history after the pause is not exposed.
7. Viewer sees a stale/lost state rather than an apparently current old marker.
8. Revoked device cannot upload or read; other devices continue.
9. A stranger/circle outsider cannot enumerate latest, timeline, track, place, export, or WebSocket data.
10. Export includes owned raw/derived data; range deletion removes it and rebuilds affected tracks/visits.
11. Backup from version N restores into a clean instance and upgrades to N+1 with counts/checksums verified.
12. Server/geocoder is offline for a day; Android records continuously, sync retries safely, and manual place naming works.

## 13. Milestones and implementation tasks

Each code-producing task follows RED → GREEN → REFACTOR, runs the focused test first, then the affected suite, and ends with a small conventional commit. Exact dependency versions are selected and pinned when Task 1 is performed, based on current stable releases and compatibility matrices.

### Milestone 0 — Product and legal foundation

#### Task 1: Record architecture and license decisions

**Files:** create `docs/adr/0001-native-android-go-postgis.md`, `docs/adr/0002-raw-derived-data.md`, `docs/adr/0003-license.md`, `docs/privacy-and-consent.md`, `LICENSE`.

**Steps:**
1. Confirm clean-room policy: no Heimdall copying; track any Dawarich-derived code explicitly.
2. Choose AGPL-3.0-or-later or Apache-2.0 before code lands.
3. Record GMS/OSS flavor, Tailscale-not-embedded, one-app-plus-PostGIS deployment, and no hidden sharing.
4. Add acceptance/non-goal language from Sections 4 and 10.
5. Verify links, license headers, and contributor guidance.

#### Task 2: Scaffold monorepo and CI

**Files:** create root `README.md`, `CONTRIBUTING.md`, `SECURITY.md`, `CODE_OF_CONDUCT.md`, `Makefile`, `.editorconfig`, `.gitignore`, workflow files.

**Tests/verification:** markdown lint, secret scan, license check, empty Go/Gradle build lanes. Commit `chore: scaffold opencircle monorepo`.

### Milestone 1 — Contract, database, and server shell

#### Task 3: Define OpenAPI v1

**Files:** create `api/openapi.yaml`, `api/examples/*.json`, `server/internal/generated/`, `android/core/network/.../generated/`.

**Steps:** write failing schema/example validation; define enrollment, batches, circles/latest, timeline, tracks, places, visits, corrections, exports, errors, pagination; generate clients; validate examples in CI.

#### Task 4: Create server process and configuration

**Files:** `server/cmd/opencircle/main.go`, `server/internal/platform/config/config.go`, `httpserver/server.go`, `logging/logging.go`.

**Tests:** invalid/missing config, secret-file handling, graceful shutdown. Run `go test ./...` and `go vet ./...`.

#### Task 5: Add PostGIS migrations and sqlc queries

**Files:** `server/db/migrations/000001_extensions.sql` through identity/raw/derived/audit migrations; `server/db/queries/*.sql`; `server/sqlc.yaml`.

**Tests:** migrate up/down in Testcontainers; assert SRID, constraints, unique keys, GiST/B-tree indexes, and foreign-key behavior.

#### Task 6: Add health, readiness, and metrics

**Files:** `server/internal/platform/httpserver/health.go`, `metrics/metrics.go`; update `api/openapi.yaml`.

**Tests:** liveness without DB, readiness failure/recovery, metrics contain no location/user/token labels.

### Milestone 2 — Enrollment, auth, and circles

#### Task 7: Implement one-time enrollment and device tokens

**Files:** `server/internal/auth/enrollment.go`, `token.go`, `middleware.go`, `server/cmd/opencircle/admin.go`.

**Tests:** expiry, one use, hash-at-rest, token prefix lookup, constant-time verification, revocation, no secret logging.

#### Task 8: Implement users/circles/invitations/sharing

**Files:** `server/internal/circles/{service,repository,http}.go`, auth policies.

**Tests:** role and consent matrix, invitation expiry/use limit, leave/rejoin, sharing pause, `sharing_started_at` history boundary.

### Milestone 3 — Android shell and enrollment

#### Task 9: Scaffold modern Android project

**Files:** `android/settings.gradle.kts`, root/app/module Gradle files, `gradle/libs.versions.toml`, convention plugins.

**Verification:** `./gradlew test lint assembleGmsDebug assembleOssDebug`; inspect both APK manifests and package metadata.

#### Task 10: Implement design system/navigation/application state

**Files:** `core/designsystem`, `app/navigation`, `app/OpenCircleApplication.kt`, feature placeholders.

**Tests:** theme, accessibility semantics, navigation restoration, dark/light and large text screenshots.

#### Task 11: Implement server enrollment

**Files:** `data/auth`, `feature/onboarding`, `core/network/ServerClientFactory.kt`, Keystore token store.

**Tests:** URL normalization, connection/certificate errors, one-time code exchange, token never in logs/Room, server switching clears scoped caches safely.

#### Task 12: Implement staged permission onboarding

**Files:** `feature/onboarding/Permission*`, `service/location/PermissionState.kt`, manifest flavor overlays.

**Tests:** each grant/deny/block/approximate combination, Android version branches, view-only path, settings return/recheck.

### Milestone 4 — Reliable capture and offline sync

#### Task 13: Define location/activity engines and fakes

**Files:** `location-api`, `location-gms`, `location-platform`, `core/testing/FakeLocationEngine.kt`.

**Tests:** engine contract, cancellation, provider disable/recovery, activity permission absent, GMS unavailable fallback.

#### Task 14: Build Room observation outbox

**Files:** `core/database/entity/ObservationEntity.kt`, DAOs, migrations, `data/tracking/ObservationRepository.kt`.

**Tests:** UUID/sequence uniqueness, ordered batches, retry metadata, migration, purge only acknowledged rows.

#### Task 15: Build foreground tracking service

**Files:** `service/location/TrackingService.kt`, `TrackingNotification.kt`, receivers, sampling state machine, manifest.

**Tests:** start only from allowed user action, notification timing/actions, pause, process death, permission revoked, boot opt-in, service type declarations.

#### Task 16: Implement adaptive sampling

**Files:** `service/location/SamplingPolicy.kt`, profile settings UI/diagnostics.

**Tests:** still/walk/vehicle transitions, hysteresis, high-detail timeout, bounds, no fabricated activity.

#### Task 17: Implement batch upload worker

**Files:** `sync/ObservationUploadWorker.kt`, `UploadScheduler.kt`, network DTO mapping.

**Tests:** 500-row batching, gzip, partial rejection, duplicate acknowledgement, retry/backoff, auth failure, process death between response and DB transaction.

### Milestone 5 — Server ingestion and live current location

#### Task 18: Implement idempotent sample ingestion

**Files:** `server/internal/ingest/{model,validate,service,repository,http}.go`.

**Tests:** malformed/partial batches, UUID idempotency, duplicate sequence, finite/ranged fields, body limit, transaction rollback, commit-before-job/publication.

#### Task 19: Implement anomaly marking

**Files:** `server/internal/derive/anomaly/*.go`, SQL queries, golden fixtures.

**Tests:** null island, accuracy, teleport sandwich, valid fast travel, boundaries, late points; confirm source rows remain.

#### Task 20: Implement latest-location and WebSocket hub

**Files:** `server/internal/latest`, `server/internal/realtime`; Android `data/circles` and `feature/map` live repository.

**Tests:** authorized latest only, sharing pause, stale age, reconnect/dedup, backpressure, no historical leak after sharing boundary.

### Milestone 6 — Tracks and walking classification

#### Task 21: Implement deterministic track derivation

**Files:** `server/internal/derive/track/{segmenter,builder,reprocessor}.go`, SQL.

**Tests:** time/distance gap, device switch, singleton, out-of-order and late upload, overlap rebuild, SRID 4326, distance units, stable rerun.

#### Task 22: Implement activity fusion and segments

**Files:** `server/internal/derive/activity/{smoothing,classifier,fusion,segments}.go`.

**Tests:** labelled walk/non-walk fixture set, short contradictions, client confidence priority, OSS fallback, unknown, manual correction overlay, algorithm-version rebuild.

**MVP quality gate:** meet a documented precision/recall target on the labelled walking-vs-not fixture corpus before exposing stronger labels by default.

#### Task 23: Serve tracks and simplified GeoJSON

**Files:** `server/internal/tracks/{http,service,repository}.go`; Android history map repository/layers.

**Tests:** cursor/range limits, endpoints retained, simplification bounds, segment colors/confidence, huge track memory bound.

### Milestone 7 — Visits, frequent places, and names

#### Task 24: Implement stay-point detector

**Files:** `server/internal/derive/stay/{detector,merge,confidence}.go`.

**Tests:** dwell/radius/min-points, slow-walk drift cap, brief re-entry, long gaps, poor accuracy, stationary speed, edge overlap.

#### Task 25: Implement visits and manual review

**Files:** `server/internal/visits`; Android `data/places`, `feature/places/VisitReviewScreen.kt`.

**Tests:** suggested/confirmed/declined, explainable confidence, duplicate detection, edits, manual status preserved on rebuild.

#### Task 26: Implement recurring-place clustering

**Files:** `server/internal/derive/place/{matcher,clusterer,suggester}.go` and PostGIS SQL.

**Tests:** DBSCAN grouping, nearby distinct apartments/floors limitation, manual place priority, repeated visits, category suggestions, no silent School assignment.

#### Task 27: Implement optional reverse geocoding

**Files:** `server/internal/places/geocode/{provider,photon,nominatim,cache,limiter}.go`, configuration/docs.

**Tests:** disabled mode, cache hit, provider normalization, attribution, global rate limit, timeout/retry, manual name never overwritten.

### Milestone 8 — Timeline and corrections

#### Task 28: Implement timeline assembler

**Files:** `server/internal/timeline/{assembler,query,http}.go`.

**Tests:** interleaving, local day, midnight continuation, DST, summaries, bounds, range cap, paused sharing visibility.

#### Task 29: Build Android timeline/map integration

**Files:** `feature/timeline/*`, historical `feature/map/*`, Room cache.

**Tests:** loading/error/offline cache, visit/journey cards, map focus, large lists, accessibility, stale cache labels.

#### Task 30: Implement place/activity corrections

**Files:** server PATCH handlers/correction overlay; Android editors.

**Tests:** ownership, audit event, reprocess preservation, correction removal/reversion, timeline cache invalidation.

### Milestone 9 — Data control and operational release

#### Task 31: Implement export and deletion

**Files:** `server/internal/export`, `server/internal/deletion`, Android settings screens.

**Tests:** GeoJSON/GPX/JSON validity, job authorization/expiry, range delete preview, cascade/rebuild, full deletion, backups unaffected but documented.

#### Task 32: Create production Docker image and Compose

**Files:** `server/Dockerfile`, `compose.yaml`, `.env.example`, entrypoint/admin scripts.

**Tests:** clean `docker compose up -d`, migration lock, non-root, read-only filesystem where possible, DB not host-exposed, health/readiness, graceful restart, amd64/arm64 build.

#### Task 33: Implement backup/restore and upgrade verification

**Files:** `docs/backup-restore.md`, `docs/upgrades.md`, `tools/verify-compose.sh`, CI e2e.

**Tests:** seed → backup → destroy → restore → compare counts/checksums → upgrade; simulate interrupted migration and document recovery.

#### Task 34: Complete privacy, security, and abuse review

**Files:** `SECURITY.md`, privacy/consent docs, threat model, Android privacy policy/disclosure.

**Verification:** endpoint authorization matrix, token/log scan, container scan, dependency audit, invite/device revocation, consent UX review, no hidden start/sharing paths.

#### Task 35: Physical-device and battery release gate

**Artifacts:** `docs/release-validation/<version>.md` with device/OS matrix, 24-hour scenarios, gaps, queue recovery, battery deltas, OEM notes, screenshots, Play declarations.

**Gate:** do not call the app reliable until process death, reboot, offline backlog, revoked permissions, and representative OEM battery management have been exercised on physical devices.

#### Task 36: Publish v0.1.0

**Steps:** pin image digests/tags, build signed Android artifacts, generate SBOM/provenance/checksums, run full server/Android/e2e suites, verify fresh install and upgrade, publish release notes with limitations and no-safety-guarantee statement.

## 14. Risks and mitigations

| Risk | Impact | Mitigation |
|---|---|---|
| Android kills background work | Missing history | Foreground service, persisted state, diagnostics, process/reboot tests, OEM field matrix |
| Background-location Play rejection | Distribution blocked | Prominent disclosure, core-function justification, policy artifacts, OSS/sideload path |
| Battery drain | Users disable tracking | Adaptive sampling, no background WebSocket, field benchmarks, user profiles |
| GPS drift creates false walks/visits | Wrong timeline | Accuracy/anomaly flags, drift-capped stay detector, confidence, manual review |
| Speed-only activity errors | Mislabels walking/driving | Client AR fusion, smoothing/hysteresis, unknown state, corrections, labelled quality gate |
| Repeated places collapse incorrectly | Wrong Home/Work | Per-user radii, visit-center clustering, manual split/edit; document vertical-building limits |
| Public geocoder/tile policy violation | Blocking/rate limits | Configurable providers, caching, rate limiter, attribution, manual/offline behavior |
| Late uploads mutate history | Confusing changes | Overlap reprocessing, algorithm versions, deterministic tests, UI “processing” state |
| Sensitive data leak from tailnet/backup/log | Severe privacy harm | Auth even on Tailscale, no default secrets, redaction, scoped access, backup warnings |
| Heimdall/Dawarich license misuse | Legal/project risk | Clean-room implementation, provenance notes, no Heimdall source reuse, AGPL compliance review |
| Scope expands toward all Life360 features | Delayed usable release | Hold MVP to capture, live latest, paths, walking, places, timeline, export/delete |

## 15. Definition of done for v0.1

- Fresh Docker deployment is healthy through one documented command and survives restart.
- Android GMS debug/release candidate and OSS debug variants build from a clean checkout.
- A physical Android phone records through screen-off, process death recovery, hours offline, and subsequent sync with no duplicate/lost acknowledged samples.
- Walking-versus-not quality meets the documented fixture threshold and uncertain cases remain unknown/low-confidence.
- Recurring visits can be named Home/Work/School manually; a name is reflected in future and historical linked timeline entries.
- Timeline accurately interleaves places and journeys across timezone/DST/midnight cases.
- Circle live view respects explicit sharing and shows age/accuracy/stale state.
- Cross-user/cross-circle access tests pass for every data endpoint and WebSocket.
- Device revocation, pause, export, range deletion, and full deletion are verified end to end.
- Backup/restore and one versioned migration upgrade are tested against real containers.
- Documentation states privacy model, operator trust, map/geocoder dependencies, Tailscale setup, update/backup procedure, battery limitations, and no emergency-service guarantee.
