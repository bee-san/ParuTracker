# ADR 0002: Preserve raw observations and rebuild derived data

- Status: Accepted
- Date: 2026-07-21

## Context

GPS quality, late uploads, activity evidence, and place-detection heuristics
change over time. Rewriting observations would make results unauditable and
algorithm improvements irreproducible. Manual corrections must not disappear
when history is recalculated.

## Decision

Treat each client-generated location sample as immutable source data. Ingestion
is idempotent by sample identifier and records capture and receipt times
separately. Anomaly processing marks samples and explains exclusions; it does
not silently delete or alter them.

Tracks, activity segments, visits, places, and timeline projections are
derived. Derived rows carry an `algorithm_version` and can be rebuilt over a
bounded overlap window when late data arrives or an algorithm changes. Manual
place edits, visit decisions, and activity corrections are separate,
authoritative overlays preserved across rebuilds.

User-requested deletion is the exception to raw-data preservation. Deleting raw
data invalidates and rebuilds every affected derived object. Audit events must
describe the action without embedding coordinates.

## Consequences

Storage use is higher, and migrations and jobs must distinguish source,
derived, and manual state. In return, derivation is deterministic, corrections
are durable, and users can understand why an item appeared. Backups can retain
deleted data until their retention window expires, which must be disclosed.
