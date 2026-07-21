# Derivation algorithms

ParuTracker preserves raw samples and treats every result in this document as
an estimate. Thresholds are versioned configuration, not universal facts.
Derived rows store `algorithm_version`, confidence, and evidence source.

## Pipeline

```text
validate and insert raw samples
  -> mark anomalies
  -> segment tracks
  -> fuse activity and segment modes
  -> detect stay points and visits
  -> cluster recurring places and optionally geocode
  -> assemble local-day timeline
```

Jobs are idempotent and coalesced by user/time window. New or late observations
reprocess a bounded overlap around the affected interval. The same source,
configuration, algorithm version, and manual overlays must produce the same
result.

## Validation and anomaly marking

Reject non-finite/out-of-range coordinates, malformed timestamps, oversized
metadata, or invalid enumerations. A batch may accept valid samples while
returning per-item rejection for invalid ones.

After insertion, mark rather than delete:

- null-island `(0,0)` observations;
- accuracy worse than an initial 100 m threshold;
- impossible capture times; and
- an impossible-speed sandwich where an isolated teleport is inconsistent with
  both neighbors.

Do not classify valid fast travel from one pair alone. Keep reason codes and
metric counts without coordinate labels.

## Track segmentation

Sort eligible observations by device, `captured_at`, and stable ID. Start a new
track at an initial 10-minute time gap, device switch, implausible jump, or
explicit long-visit boundary. Use typed metres and seconds and PostGIS geography
for geodesic distance.

A track path requires two or more points. Preserve original ordering and retain
endpoints when simplifying map output. Late points can merge or split adjacent
tracks, so rebuild overlap on both sides of changed data.

## Activity fusion

Median-smooth pairwise speed over five observations or an equivalent bounded
time window. Initial server-only evidence bands are approximately:

| Evidence | Initial interpretation |
| --- | --- |
| `< 0.5 m/s` | stationary candidate |
| `0.5–2.2 m/s` | walking candidate |
| higher non-vehicle range | running/cycling ambiguous |
| sustained vehicle speed | driving candidate |

These bands are weak evidence. Fusion precedence is:

1. user correction;
2. sustained high-confidence client activity evidence;
3. consistent provider/GPS speed and acceleration;
4. unknown.

Apply hysteresis and an initial 60-second minimum segment duration. Merge
adjacent segments with the same mode when gaps and confidence permit. Brief
contradictions do not split a journey. Medium-confidence UI labels use language
such as "Likely walking"; uncertainty remains `unknown`.

Before stronger default labels ship, evaluate a labelled, synthetic or
consented fixture corpus. Report walking-versus-not precision and recall,
fixture composition, algorithm version, and threshold. Do not train models from
user history without a separate, explicit consent and privacy decision.

## Stay points and visits

The initial deterministic sweep uses:

- 75 m radius;
- 10-minute minimum dwell;
- at least three points;
- 15-minute maximum inter-sample gap; and
- a running-centroid drift cap of 1.5 times the radius.

Exclude marked anomalies and sustained movement. The drift cap prevents slow
walking from dragging a stay indefinitely. Merge a brief re-entry only when
both time gap and centroid distance satisfy versioned limits. Emit a suggested
visit with an explainable confidence breakdown; a user confirms, declines, or
edits it.

Poor GPS, sparse sampling, tall buildings, and close apartments can create
false or merged visits. Confidence and manual review are required.

## Recurring places

Run PostGIS DBSCAN over visit centers, not all raw observations. Suggest a
recurring place after at least three qualifying visits or a configured dwell
total. Match a visit to an existing user place within the greater of its radius
or 50 m, preferring manually edited places and then distance.

Reverse-geocode a place center once through a configured, rate-limited provider
and cache response plus attribution. It is disabled by default. A provider
result never overwrites a manual name/category/radius.

Overnight repetition may suggest Home; repeated weekday daytime dwell may
suggest Work after excluding confirmed Home. School is never silently assigned.
Vertical separation and adjacent units generally cannot be distinguished by
consumer GPS, so manual split/edit remains necessary.

## Timeline assembly

Query tracks and visits overlapping one requested local day. Preserve one
canonical UTC track while presenting portions on each side of local midnight.
Interleave by effective local start, include summary distance and durations,
return bounded map references, and test both DST transitions.

## Rebuild and correction rules

- Algorithm changes increment the version and are rolled out with a bounded or
  full rebuild plan.
- A correction is a separate overlay, not mutation of source evidence.
- Confirmed/declined visits and manually edited places survive rebuild.
- Deletion removes affected derived rows and recomputes neighbors.
- Export identifies raw evidence separately from inferred and corrected data.

## Known limits

No algorithm guarantees transportation mode, presence at a place, intent,
companionship, or personal safety. Missing samples can hide movement; drift can
invent movement; delayed uploads can change history; map matching is not
performed. Present confidence and source instead of certainty.
