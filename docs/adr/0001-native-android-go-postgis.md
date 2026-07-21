# ADR 0001: Native Android, Go, and PostGIS architecture

- Status: Accepted
- Date: 2026-07-21

## Context

ParuTracker needs durable background capture on Android, useful offline
behavior, household-scale self-hosting, geospatial history, and live foreground
viewing. The system must not depend on Google services, Tailscale, or a hosted
vendor even when it integrates with them.

## Decision

Build a native Kotlin/Jetpack Compose app with a user-started location
foreground service, Room outbox, and WorkManager sync. Ship two flavors:
`gms` uses Google Fused Location Provider and Activity Recognition; `oss` uses
Android platform location and leaves unsupported activity evidence unknown.

Build an API-first Go service with a versioned REST API and foreground
WebSocket updates. Run API, migrations, and PostgreSQL-backed jobs in one
application image. Store geospatial data in PostgreSQL/PostGIS. The household
deployment consists of that application container and one database container;
Redis is not required.

Support Tailscale Serve and MagicDNS as operator choices without embedding a
Tailscale sidecar, SDK, account, or auth key. Ordinary HTTPS reverse proxies
remain first-class.

Continuous tracking and circle sharing require separate, explicit user
actions. Neither an administrator nor server operator receives an in-product
control that silently starts tracking or forces sharing.

## Consequences

Native Android work is larger than a cross-platform foreground-only client,
but foreground-service, process lifecycle, permissions, and offline persistence
can be modeled directly. PostGIS enables server-side analytics, so the operator
can read coordinates and end-to-end coordinate encryption is deferred.
Google-specific capabilities cannot become assumptions in shared modules.

The app is not an emergency or safety service and cannot promise uninterrupted
capture. Android force-stop, permission revocation, battery management, poor
GPS, network loss, and host outages all create gaps.
