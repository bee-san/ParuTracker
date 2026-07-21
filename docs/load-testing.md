# Household load testing

`tools/verify-household-load.sh` is the reproducible capacity and derivation
drill for the household target in `plan.md`. Its default profile stores
10,000,000 PostGIS observations for 20 people and then proves that the
production worker catches up after one four-day offline upload burst without
crossing explicit memory bounds.

This is a destructive test. It always creates a uniquely named Compose project
and, by default, removes that project's containers, database, export volume,
and networks when it exits. It never connects to an existing ParuTracker
database.

## What the drill proves

The fixture is deterministic and has two parts:

- A historical installation baseline, already marked as processed, brings the
  database to the requested total observation count.
- A delayed burst contains per-minute observations captured over several days
  and received at one timestamp. It alternates stationary home/work periods
  with walking journeys and is initially underived.

The script then:

1. Builds and starts the current application and PostGIS images.
2. Streams the baseline into PostgreSQL in bounded batches.
3. Inserts the complete offline burst and all per-user rebuild jobs.
4. Waits for the production derivation worker to drain the queue.
5. Verifies raw, track, segment, visit, place, association, and watermark
   counts.
6. Requeues the same windows and requires identical counts and checksums.
7. Measures cgroup-v2 peak memory for both containers and fails above the
   configured bounds.
8. Rejects worker failures, OOM kills, container restarts, incomplete
   derivation, and leftover Compose resources.

The baseline intentionally bypasses the HTTP ingestion API and starts in a
processed state. This keeps the full drill focused on indexed PostGIS capacity
and the realistic pending-work boundary instead of spending hours issuing
millions of synthetic HTTP requests. API validation, authentication,
idempotency, and small out-of-order batches are covered by the Compose and
worker end-to-end drills.

Checksums use two independent PostgreSQL 64-bit row hashes, one XOR aggregate,
one numeric sum aggregate, the row count, and an MD5 rendering of those
constant-memory aggregates. They are deterministic for the pinned PostgreSQL
major version without sorting or materializing all rows in the client.

## Run it

Run the full target:

```sh
./tools/verify-household-load.sh
```

Run the smaller smoke profile:

```sh
./tools/verify-household-load.sh --smoke
```

The smoke defaults are 20,000 total observations, four people, a three-day
burst sampled every six minutes, a 512 MiB application peak, and a 2 GiB
database peak. It exercises the same assertions, both derivation passes, and
cleanup path as the full profile.

Important configuration:

| Variable | Full default | Purpose |
| --- | ---: | --- |
| `PARUTRACKER_LOAD_MODE` | `full` | `full` or `smoke`; command flags take precedence |
| `PARUTRACKER_LOAD_SAMPLES` | `10000000` | Total baseline plus burst observations |
| `PARUTRACKER_LOAD_USERS` | `20` | Household members, from 1 through 20 |
| `PARUTRACKER_LOAD_BURST_DAYS` | `4` | Offline capture duration, at least 3 |
| `PARUTRACKER_LOAD_SAMPLES_PER_DAY` | `1440` | Samples per user per burst day |
| `PARUTRACKER_LOAD_SEED_BATCH_SIZE` | `250000` | Historical rows per transaction |
| `PARUTRACKER_LOAD_TIMEOUT_SECONDS` | `21600` | Timeout for each queue pass |
| `PARUTRACKER_LOAD_SERVER_MEMORY_MAX_MIB` | `1024` | Application cgroup peak assertion |
| `PARUTRACKER_LOAD_DATABASE_MEMORY_MAX_MIB` | `12288` | PostGIS cgroup peak assertion |
| `PARUTRACKER_LOAD_BUILD` | `1` | Set to `0` to use an existing image |
| `PARUTRACKER_LOAD_KEEP_ON_FAILURE` | `0` | Set to `1` for failure investigation |
| `PARUTRACKER_LOAD_PROJECT` | generated | Isolated Compose project name |
| `PARUTRACKER_LOAD_HOST_PORT` | generated | Loopback application port |

For a custom reduced run, the total must be at least
`users * burst days * samples per day`. Keep at least 144 samples per user-day
so the visit and recurring-place fixture remains meaningful.

## Full-profile resources

Plan for a Linux host or Docker VM with:

- 4 or more CPU cores;
- 16 GiB RAM, with at least 14 GiB available to Docker;
- 25 GiB free fast-SSD space for database files, indexes, WAL, image build
  layers, and transient replay bloat;
- cgroup v2 with readable `memory.current` and `memory.peak`; and
- up to six hours without host sleep or Docker restarts.

The full script's enforced peaks are 1 GiB for the Go application and 12 GiB
for PostgreSQL. Those are assertions, not Docker hard limits. PostgreSQL's
cgroup peak includes its page cache, so it is intentionally higher than the
worker process bound.

A 1,000,000-row calibration on 2026-07-21 used the full 20-user,
115,200-observation burst. On a 16-vCPU Xeon Platinum 8488C VM with NVMe/XFS,
Docker 25, overlay2, and cgroup v2, it completed in 171 seconds. Seeding took
28 seconds, first catch-up 53 seconds, and deterministic replay 63 seconds.
The resulting database was 889.4 MiB; application and database cgroup peaks
were 36.1 MiB and 2,078.4 MiB.

Based on that measured storage slope and fixed-size burst, expect the 10M
profile to consume about 8 to 10 GiB of live database space and peak around
10 to 12 GiB of database cgroup memory while checksum scans warm the page
cache. Keep 25 GiB free for WAL, images, and transient replay bloat. Expected
wall time is about 12 to 30 minutes on comparable hardware, 30 to 120 minutes
on a current four-to-eight-core SSD host, and potentially several hours on
slow Docker Desktop storage. The six-hour default timeout leaves room for the
latter without weakening any assertion.

The calibration is not 10M evidence. Do not claim a 10M result from it, the
smoke profile, or these estimates. Record the script's exact summary, hardware,
Docker version, and commit for every full run.

## Interpreting output

Success prints a line-oriented record suitable for a build log. The
`derived_counts` fields are, in order:

```text
tracks|segments|track_samples|visits|visit_samples|places|watermarks
```

`server_memory_peak_mib` and `database_memory_peak_mib` are cgroup peaks over
the entire Compose lifetime, including migration, seeding, checksum scans,
derivation, and replay. `first_catch_up_seconds` measures the simultaneous
offline queue, while `determinism_replay_seconds` measures the second pass.
`cleanup=complete`, zero restarts, and `oom_killed=false` are mandatory.

This synthetic drill does not establish physical-device capture reliability,
OEM background behavior, mobile battery life, geocoder throughput, or a
production service-level objective.
