#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

usage() {
  cat <<'EOF'
Usage: ./tools/verify-household-load.sh [--smoke|--full]

Runs an isolated, destructive PostGIS household-load drill. The default is the
full profile with 10,000,000 observations. Use --smoke for a fast local check.
All configuration variables are documented in docs/load-testing.md.
EOF
}

mode="${PARUTRACKER_LOAD_MODE:-full}"
while (($# > 0)); do
  case "$1" in
    --smoke) mode=smoke ;;
    --full) mode=full ;;
    --help|-h)
      usage
      exit 0
      ;;
    *)
      printf 'unknown argument: %s\n' "$1" >&2
      usage >&2
      exit 2
      ;;
  esac
  shift
done

case "$mode" in
  smoke)
    default_samples=20000
    default_users=4
    default_burst_days=3
    default_samples_per_day=240
    default_seed_batch=20000
    default_timeout=600
    default_server_memory_mib=512
    default_database_memory_mib=2048
    ;;
  full)
    default_samples=10000000
    default_users=20
    default_burst_days=4
    default_samples_per_day=1440
    default_seed_batch=250000
    default_timeout=21600
    default_server_memory_mib=1024
    default_database_memory_mib=12288
    ;;
  *)
    printf 'PARUTRACKER_LOAD_MODE must be smoke or full\n' >&2
    exit 2
    ;;
esac

total_samples="${PARUTRACKER_LOAD_SAMPLES:-$default_samples}"
user_count="${PARUTRACKER_LOAD_USERS:-$default_users}"
burst_days="${PARUTRACKER_LOAD_BURST_DAYS:-$default_burst_days}"
samples_per_day="${PARUTRACKER_LOAD_SAMPLES_PER_DAY:-$default_samples_per_day}"
seed_batch_size="${PARUTRACKER_LOAD_SEED_BATCH_SIZE:-$default_seed_batch}"
queue_timeout_seconds="${PARUTRACKER_LOAD_TIMEOUT_SECONDS:-$default_timeout}"
server_memory_max_mib="${PARUTRACKER_LOAD_SERVER_MEMORY_MAX_MIB:-$default_server_memory_mib}"
database_memory_max_mib="${PARUTRACKER_LOAD_DATABASE_MEMORY_MAX_MIB:-$default_database_memory_mib}"
keep_on_failure="${PARUTRACKER_LOAD_KEEP_ON_FAILURE:-0}"
build_image="${PARUTRACKER_LOAD_BUILD:-1}"

require_integer() {
  local name="$1"
  local value="$2"
  local minimum="$3"
  local maximum="$4"
  if [[ ! "$value" =~ ^[0-9]+$ ]] ||
    ((10#$value < minimum || 10#$value > maximum)); then
    printf '%s must be an integer from %s through %s (got %q)\n' \
      "$name" "$minimum" "$maximum" "$value" >&2
    exit 2
  fi
}

require_flag() {
  local name="$1"
  local value="$2"
  if [[ "$value" != 0 && "$value" != 1 ]]; then
    printf '%s must be 0 or 1 (got %q)\n' "$name" "$value" >&2
    exit 2
  fi
}

require_integer PARUTRACKER_LOAD_SAMPLES "$total_samples" 1 100000000
require_integer PARUTRACKER_LOAD_USERS "$user_count" 1 20
require_integer PARUTRACKER_LOAD_BURST_DAYS "$burst_days" 3 30
require_integer PARUTRACKER_LOAD_SAMPLES_PER_DAY "$samples_per_day" 144 86400
require_integer PARUTRACKER_LOAD_SEED_BATCH_SIZE "$seed_batch_size" 1000 1000000
require_integer PARUTRACKER_LOAD_TIMEOUT_SECONDS "$queue_timeout_seconds" 30 86400
require_integer PARUTRACKER_LOAD_SERVER_MEMORY_MAX_MIB "$server_memory_max_mib" 128 65536
require_integer PARUTRACKER_LOAD_DATABASE_MEMORY_MAX_MIB "$database_memory_max_mib" 256 131072
require_flag PARUTRACKER_LOAD_KEEP_ON_FAILURE "$keep_on_failure"
require_flag PARUTRACKER_LOAD_BUILD "$build_image"

total_samples=$((10#$total_samples))
user_count=$((10#$user_count))
burst_days=$((10#$burst_days))
samples_per_day=$((10#$samples_per_day))
seed_batch_size=$((10#$seed_batch_size))
queue_timeout_seconds=$((10#$queue_timeout_seconds))
server_memory_max_mib=$((10#$server_memory_max_mib))
database_memory_max_mib=$((10#$database_memory_max_mib))

burst_samples=$((user_count * burst_days * samples_per_day))
if ((total_samples < burst_samples)); then
  printf 'PARUTRACKER_LOAD_SAMPLES=%s is smaller than the configured burst (%s)\n' \
    "$total_samples" "$burst_samples" >&2
  exit 2
fi
baseline_samples=$((total_samples - burst_samples))

for command in docker awk date grep; do
  command -v "$command" >/dev/null 2>&1 || {
    printf '%s is required\n' "$command" >&2
    exit 1
  }
done
docker compose version >/dev/null
docker info >/dev/null

project_name="${PARUTRACKER_LOAD_PROJECT:-parutracker-load-${mode}-$$}"
if [[ ! "$project_name" =~ ^[a-z0-9][a-z0-9_-]*$ ]]; then
  printf 'PARUTRACKER_LOAD_PROJECT contains unsupported characters: %q\n' \
    "$project_name" >&2
  exit 2
fi
if docker ps -a --quiet \
  --filter "label=com.docker.compose.project=$project_name" |
  grep -q . ||
  docker volume ls --quiet \
    --filter "label=com.docker.compose.project=$project_name" |
    grep -q . ||
  docker network ls --quiet \
    --filter "label=com.docker.compose.project=$project_name" |
    grep -q .; then
  printf 'Compose project %q already has resources; refusing destructive reuse\n' \
    "$project_name" >&2
  exit 1
fi

work_dir="$(mktemp -d)"
chmod 0700 "$work_dir"
cleaned=0

export COMPOSE_PROJECT_NAME="$project_name"
export PARUTRACKER_BOOTSTRAP_ADMIN_SECRET="${PARUTRACKER_BOOTSTRAP_ADMIN_SECRET:-b11376bd63909fd2ca4de815248a476702418d984534be90a8447c8bdc5778f1}"
export PARUTRACKER_DB_PASSWORD="${PARUTRACKER_DB_PASSWORD:-household-load-database-password}"
export PARUTRACKER_HOST_PORT="${PARUTRACKER_LOAD_HOST_PORT:-$((20000 + $$ % 20000))}"
export PARUTRACKER_IMAGE="${PARUTRACKER_IMAGE:-parutracker/server:household-load}"
export PARUTRACKER_VERSION="${PARUTRACKER_VERSION:-0.1.0-household-load}"
export PARUTRACKER_VCS_REF="${PARUTRACKER_VCS_REF:-local-household-load}"
export PARUTRACKER_GEOCODER_URL=

cleanup() {
  local status=$?
  if ((cleaned == 0)); then
    if ((status != 0)); then
      printf 'Household load verification failed; recent Compose logs follow.\n' >&2
      docker compose logs --no-color --tail=200 >&2 2>/dev/null || true
    fi
    if ((status == 0 || keep_on_failure == 0)); then
      docker compose down --volumes --remove-orphans >/dev/null 2>&1 || true
      rm -rf "$work_dir"
    else
      printf 'Preserved failed project %s and work directory %s\n' \
        "$project_name" "$work_dir" >&2
    fi
  fi
  return "$status"
}
trap cleanup EXIT

fail() {
  printf 'household load verification failed: %s\n' "$*" >&2
  exit 1
}

database_scalar() {
  docker compose exec -T db psql -XAtq \
    --set ON_ERROR_STOP=1 \
    --username parutracker \
    --dbname parutracker \
    --command "$1"
}

memory_value() {
  local service="$1"
  local field="$2"
  local value
  value="$(
    docker compose exec -T "$service" \
      sh -c 'cat "/sys/fs/cgroup/$1"' sh "$field" 2>/dev/null
  )" || fail "$service does not expose cgroup v2 $field"
  [[ "$value" =~ ^[0-9]+$ ]] ||
    fail "$service returned a non-numeric cgroup $field value: $value"
  printf '%s\n' "$value"
}

format_mib() {
  awk -v bytes="$1" 'BEGIN {printf "%.1f", bytes / 1048576}'
}

raw_fingerprint() {
  database_scalar "
    WITH canonical AS (
      SELECT concat_ws(
        '|',
        id::text,
        user_id::text,
        device_id::text,
        to_char(captured_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US'),
        to_char(received_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US'),
        encode(ST_AsEWKB(position::geometry), 'hex'),
        accuracy_m::text,
        COALESCE(altitude_m::text, ''),
        COALESCE(vertical_accuracy_m::text, ''),
        COALESCE(speed_mps::text, ''),
        COALESCE(bearing_deg::text, ''),
        COALESCE(bearing_accuracy_deg::text, ''),
        COALESCE(activity_type, ''),
        COALESCE(activity_confidence::text, ''),
        COALESCE(activity_source, ''),
        COALESCE(battery_percent::text, ''),
        COALESCE(is_charging::text, ''),
        is_mock::text,
        COALESCE(provider, ''),
        COALESCE(sequence_number::text, ''),
        COALESCE(client_timezone, ''),
        metadata::text
      ) AS value
      FROM location_samples
    ), aggregate AS (
      SELECT count(*) AS rows,
             bit_xor(hashtextextended(value, 104729)) AS xor_hash,
             sum(hashtextextended(value, 130363)::numeric) AS sum_hash
      FROM canonical
    )
    SELECT md5(concat_ws(':', rows::text, xor_hash::text, sum_hash::text))
    FROM aggregate"
}

derived_fingerprint() {
  database_scalar "
    WITH canonical AS (
      SELECT concat_ws(
        '|', 'track', id::text, user_id::text,
        to_char(started_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US'),
        to_char(ended_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US'),
        encode(ST_AsEWKB(path), 'hex'), distance_m::text, duration_s::text,
        dominant_activity, confidence::text, algorithm_version
      ) AS value
      FROM tracks
      UNION ALL
      SELECT concat_ws(
        '|', 'segment', segment.id::text, segment.track_id::text,
        to_char(segment.started_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US'),
        to_char(segment.ended_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US'),
        encode(ST_AsEWKB(segment.path), 'hex'), segment.distance_m::text,
        segment.duration_s::text, segment.activity, segment.confidence::text,
        segment.source, segment.manual_override::text, segment.algorithm_version
      )
      FROM track_segments segment
      UNION ALL
      SELECT concat_ws(
        '|', 'track_sample', track_id::text, sample_id::text, ordinal::text
      )
      FROM track_samples
      UNION ALL
      SELECT concat_ws(
        '|', 'visit', id::text, user_id::text, COALESCE(place_id::text, ''),
        COALESCE(derivation_key, ''),
        to_char(started_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US'),
        to_char(ended_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US'),
        duration_s::text, encode(ST_AsEWKB(center::geometry), 'hex'),
        radius_m::text, status, confidence::text, manual_override::text,
        algorithm_version
      )
      FROM visits
      UNION ALL
      SELECT concat_ws('|', 'visit_sample', visit_id::text, sample_id::text)
      FROM visit_samples
      UNION ALL
      SELECT concat_ws(
        '|', 'place', id::text, user_id::text, COALESCE(name, ''),
        COALESCE(category, ''), encode(ST_AsEWKB(center::geometry), 'hex'),
        radius_m::text, source, visit_count::text,
        COALESCE(to_char(first_seen_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US'), ''),
        COALESCE(to_char(last_seen_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US'), '')
      )
      FROM places
      UNION ALL
      SELECT concat_ws(
        '|', 'watermark', user_id::text, pipeline,
        to_char(processed_through AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US'),
        algorithm_version
      )
      FROM derivation_watermarks
    ), aggregate AS (
      SELECT count(*) AS rows,
             bit_xor(hashtextextended(value, 32452843)) AS xor_hash,
             sum(hashtextextended(value, 49979687)::numeric) AS sum_hash
      FROM canonical
    )
    SELECT md5(concat_ws(':', rows::text, xor_hash::text, sum_hash::text))
    FROM aggregate"
}

derived_counts() {
  database_scalar "
    SELECT
      (SELECT count(*) FROM tracks),
      (SELECT count(*) FROM track_segments),
      (SELECT count(*) FROM track_samples),
      (SELECT count(*) FROM visits),
      (SELECT count(*) FROM visit_samples),
      (SELECT count(*) FROM places),
      (SELECT count(*) FROM derivation_watermarks)"
}

wait_for_jobs() {
  local source_id="$1"
  local description="$2"
  local deadline=$((SECONDS + queue_timeout_seconds))
  local status
  while ((SECONDS < deadline)); do
    status="$(
      database_scalar "
        SELECT concat_ws(
          '|',
          count(*) FILTER (WHERE status = 'queued'),
          count(*) FILTER (WHERE status = 'running'),
          count(*) FILTER (WHERE status = 'succeeded'),
          count(*) FILTER (WHERE status = 'failed'),
          count(*)
        )
        FROM derivation_rebuilds
        WHERE source_id = '$source_id'::uuid"
    )"
    IFS='|' read -r queued running succeeded failed total <<<"$status"
    if ((failed > 0)); then
      database_scalar "
        SELECT concat_ws('|', id, user_id, status, attempts, COALESCE(error_code, ''))
        FROM derivation_rebuilds
        WHERE source_id = '$source_id'::uuid
        ORDER BY user_id" >&2
      fail "$description contains failed derivation jobs"
    fi
    if ((total == user_count && queued == 0 && running == 0 && succeeded == user_count)); then
      return 0
    fi
    sleep 1
  done
  fail "timed out after ${queue_timeout_seconds}s waiting for $description (last status: $status)"
}

start_seconds="$(date +%s)"
if ((build_image == 1)); then
  docker compose up -d --build --wait
else
  docker compose up -d --no-build --wait
fi
compose_ready_seconds=$(( $(date +%s) - start_seconds ))

server_memory_start_bytes="$(memory_value server memory.current)"
database_memory_start_bytes="$(memory_value db memory.current)"

database_scalar "
  INSERT INTO users (id, display_name, timezone)
  SELECT md5('parutracker-household-load-user-v1:' || user_number)::uuid,
         format('Load household member %s', user_number),
         'UTC'
  FROM generate_series(1, $user_count) AS input(user_number);

  INSERT INTO devices (
    id, user_id, name, platform, token_hash, token_prefix, app_version
  )
  SELECT md5('parutracker-household-load-device-v1:' || user_number)::uuid,
         md5('parutracker-household-load-user-v1:' || user_number)::uuid,
         format('Load phone %s', user_number),
         'android',
         digest('parutracker-household-load-token-v1:' || user_number, 'sha256'),
         'load_' || lpad(user_number::text, 4, '0'),
         'load-fixture-v1'
  FROM generate_series(1, $user_count) AS input(user_number)"

seed_started_seconds="$(date +%s)"
batch_start=0
while ((batch_start < baseline_samples)); do
  batch_end=$((batch_start + seed_batch_size - 1))
  if ((batch_end >= baseline_samples)); then
    batch_end=$((baseline_samples - 1))
  fi
  database_scalar "
    WITH source AS (
      SELECT row_number
      FROM generate_series($batch_start::bigint, $batch_end::bigint)
        AS input(row_number)
    ), fixture AS (
      SELECT row_number,
             (row_number % $user_count + 1)::integer AS user_number,
             timestamptz '2024-12-31 22:00:00+00'
               - (
                   (($baseline_samples - 1 - row_number)::double precision
                     / GREATEST($baseline_samples - 1, 1))
                   * interval '180 days'
                 ) AS captured_at
      FROM source
    )
    INSERT INTO location_samples (
      id, user_id, device_id, captured_at, received_at, position,
      accuracy_m, speed_mps, activity_type, activity_confidence,
      activity_source, battery_percent, is_charging, is_mock, provider,
      sequence_number, client_timezone, metadata, anomaly_checked_at,
      derived_at, created_at
    )
    SELECT
      md5('parutracker-household-load-baseline-v1:' || row_number)::uuid,
      md5('parutracker-household-load-user-v1:' || user_number)::uuid,
      md5('parutracker-household-load-device-v1:' || user_number)::uuid,
      captured_at,
      timestamptz '2025-01-08 00:00:00+00',
      ST_SetSRID(
        ST_MakePoint(
          -122.42 + ((row_number % 1000)::double precision * 0.000001),
          37.70 + (user_number::double precision * 0.005)
        ),
        4326
      )::geography,
      5, 0, 'stationary', 0.95, 'client_activity', 80, false, false,
      'load_fixture', row_number / $user_count, 'UTC',
      jsonb_build_object('fixture', 'household_load', 'phase', 'baseline'),
      timestamptz '2025-01-08 00:00:00+00',
      timestamptz '2025-01-08 00:00:00+00',
      timestamptz '2025-01-08 00:00:00+00'
    FROM fixture"
  batch_start=$((batch_end + 1))
  printf 'Seeded historical baseline: %s/%s observations\n' \
    "$batch_start" "$baseline_samples"
done

database_scalar "
  WITH source AS (
    SELECT row_number
    FROM generate_series(0::bigint, $((burst_samples - 1))::bigint)
      AS input(row_number)
  ), fixture AS (
    SELECT
      row_number,
      (row_number / ($user_count * $samples_per_day))::integer AS day_number,
      ((row_number % ($user_count * $samples_per_day)) / $samples_per_day + 1)::integer
        AS user_number,
      (row_number % $samples_per_day)::integer AS slot_number
    FROM source
  ), phased AS (
    SELECT *,
           slot_number::double precision / $samples_per_day AS day_phase,
           timestamptz '2025-01-01 00:00:00+00'
             + day_number * interval '1 day'
             + slot_number * (interval '1 day' / $samples_per_day) AS captured_at
    FROM fixture
  ), positioned AS (
    SELECT *,
      CASE
        WHEN day_phase < 0.20 THEN -122.42
        WHEN day_phase < 0.30 THEN
          -122.42 + ((day_phase - 0.20) / 0.10 * 0.04)
        WHEN day_phase < 0.65 THEN -122.38
        WHEN day_phase < 0.75 THEN
          -122.38 - ((day_phase - 0.65) / 0.10 * 0.04)
        ELSE -122.42
      END + (((slot_number % 3) - 1)::double precision * 0.000001)
        AS longitude,
      CASE
        WHEN day_phase >= 0.20 AND day_phase < 0.30 THEN 'walking'
        WHEN day_phase >= 0.65 AND day_phase < 0.75 THEN 'walking'
        ELSE 'stationary'
      END AS activity
    FROM phased
  )
  INSERT INTO location_samples (
    id, user_id, device_id, captured_at, received_at, position,
    accuracy_m, speed_mps, activity_type, activity_confidence,
    activity_source, battery_percent, is_charging, is_mock, provider,
    sequence_number, client_timezone, metadata, created_at
  )
  SELECT
    md5('parutracker-household-load-burst-v1:' || row_number)::uuid,
    md5('parutracker-household-load-user-v1:' || user_number)::uuid,
    md5('parutracker-household-load-device-v1:' || user_number)::uuid,
    captured_at,
    timestamptz '2025-01-01 00:00:00+00'
      + ($burst_days + 2) * interval '1 day',
    ST_SetSRID(
      ST_MakePoint(
        longitude,
        37.70 + (user_number::double precision * 0.005)
      ),
      4326
    )::geography,
    5,
    CASE WHEN activity = 'walking' THEN 1.2 ELSE 0 END,
    activity,
    0.95,
    'client_activity',
    75,
    false,
    false,
    'load_fixture',
    1000000000::bigint + day_number * $samples_per_day + slot_number,
    'UTC',
    jsonb_build_object(
      'fixture', 'household_load',
      'phase', 'offline_burst',
      'day', day_number
    ),
    timestamptz '2025-01-01 00:00:00+00'
      + ($burst_days + 2) * interval '1 day'
  FROM positioned"
seed_seconds=$(( $(date +%s) - seed_started_seconds ))

actual_samples="$(database_scalar 'SELECT count(*) FROM location_samples')"
[[ "$actual_samples" -eq "$total_samples" ]] ||
  fail "stored $actual_samples observations, expected $total_samples"
actual_burst="$(database_scalar "
  SELECT count(*)
  FROM location_samples
  WHERE metadata @> '{\"phase\":\"offline_burst\"}'::jsonb")"
[[ "$actual_burst" -eq "$burst_samples" ]] ||
  fail "stored $actual_burst burst observations, expected $burst_samples"
receipt_span_seconds="$(database_scalar "
  SELECT EXTRACT(EPOCH FROM (max(received_at) - min(received_at)))::bigint
  FROM location_samples
  WHERE metadata @> '{\"phase\":\"offline_burst\"}'::jsonb")"
[[ "$receipt_span_seconds" -eq 0 ]] ||
  fail "offline burst receipt timestamps span ${receipt_span_seconds}s, expected 0s"
capture_span_seconds="$(database_scalar "
  SELECT EXTRACT(EPOCH FROM (max(captured_at) - min(captured_at)))::bigint
  FROM location_samples
  WHERE metadata @> '{\"phase\":\"offline_burst\"}'::jsonb")"
minimum_capture_span=$(((burst_days - 1) * 86400))
((capture_span_seconds >= minimum_capture_span)) ||
  fail "offline burst capture span is ${capture_span_seconds}s, expected at least ${minimum_capture_span}s"

raw_checksum_before="$(raw_fingerprint)"

first_source_id="8e25271a-4bea-4d5f-8e46-c2cccb13da01"
first_queue_started_seconds="$(date +%s)"
database_scalar "
  INSERT INTO derivation_rebuilds (
    user_id, from_at, to_at, pipelines, reason, source_id
  )
  SELECT
    md5('parutracker-household-load-user-v1:' || user_number)::uuid,
    timestamptz '2025-01-01 00:00:00+00',
    timestamptz '2025-01-01 00:00:00+00'
      + $burst_days * interval '1 day'
      - interval '1 microsecond',
    ARRAY['anomaly', 'tracks', 'activity', 'visits', 'places']::text[],
    'manual_request',
    '$first_source_id'::uuid
  FROM generate_series(1, $user_count) AS input(user_number)"
wait_for_jobs "$first_source_id" 'first-pass derivation queue'
first_catch_up_seconds=$(( $(date +%s) - first_queue_started_seconds ))

pending_burst="$(database_scalar "
  SELECT count(*)
  FROM location_samples
  WHERE metadata @> '{\"phase\":\"offline_burst\"}'::jsonb
    AND derived_at IS NULL
    AND NOT excluded_from_derivation")"
[[ "$pending_burst" -eq 0 ]] ||
  fail "$pending_burst non-excluded burst observations remain underived"

counts_before="$(derived_counts)"
IFS='|' read -r tracks_before segments_before track_samples_before \
  visits_before visit_samples_before places_before watermarks_before \
  <<<"$counts_before"
((tracks_before >= user_count)) ||
  fail "expected at least one track per user, got $tracks_before"
((segments_before >= user_count)) ||
  fail "expected at least one activity segment per user, got $segments_before"
((track_samples_before >= user_count)) ||
  fail "expected track provenance samples, got $track_samples_before"
((visits_before >= user_count)) ||
  fail "expected at least one visit per user, got $visits_before"
((visit_samples_before >= user_count)) ||
  fail "expected visit provenance samples, got $visit_samples_before"
((places_before >= user_count)) ||
  fail "expected at least one recurring place per user, got $places_before"
[[ "$watermarks_before" -eq $((user_count * 5)) ]] ||
  fail "stored $watermarks_before watermarks, expected $((user_count * 5))"

derived_checksum_before="$(derived_fingerprint)"

second_source_id="3f418d1f-b365-425d-8674-da6d34c10002"
replay_started_seconds="$(date +%s)"
database_scalar "
  INSERT INTO derivation_rebuilds (
    user_id, from_at, to_at, pipelines, reason, source_id
  )
  SELECT
    md5('parutracker-household-load-user-v1:' || user_number)::uuid,
    timestamptz '2025-01-01 00:00:00+00',
    timestamptz '2025-01-01 00:00:00+00'
      + $burst_days * interval '1 day'
      - interval '1 microsecond',
    ARRAY['anomaly', 'tracks', 'activity', 'visits', 'places']::text[],
    'manual_request',
    '$second_source_id'::uuid
  FROM generate_series(1, $user_count) AS input(user_number)"
wait_for_jobs "$second_source_id" 'determinism replay derivation queue'
replay_seconds=$(( $(date +%s) - replay_started_seconds ))

counts_after="$(derived_counts)"
[[ "$counts_after" == "$counts_before" ]] ||
  fail "derived counts changed after replay: before=$counts_before after=$counts_after"
derived_checksum_after="$(derived_fingerprint)"
[[ "$derived_checksum_after" == "$derived_checksum_before" ]] ||
  fail "derived checksum changed after replay: before=$derived_checksum_before after=$derived_checksum_after"
raw_checksum_after="$(raw_fingerprint)"
[[ "$raw_checksum_after" == "$raw_checksum_before" ]] ||
  fail "raw checksum changed after replay: before=$raw_checksum_before after=$raw_checksum_after"

failed_jobs="$(database_scalar "
  SELECT count(*)
  FROM derivation_rebuilds
  WHERE status = 'failed'")"
[[ "$failed_jobs" -eq 0 ]] || fail "$failed_jobs derivation jobs failed"

server_container="$(docker compose ps -q server)"
database_container="$(docker compose ps -q db)"
[[ "$(docker inspect --format '{{.State.OOMKilled}}' "$server_container")" == false ]] ||
  fail 'server container was OOM-killed'
[[ "$(docker inspect --format '{{.State.OOMKilled}}' "$database_container")" == false ]] ||
  fail 'database container was OOM-killed'
[[ "$(docker inspect --format '{{.RestartCount}}' "$server_container")" -eq 0 ]] ||
  fail 'server container restarted during the drill'
[[ "$(docker inspect --format '{{.RestartCount}}' "$database_container")" -eq 0 ]] ||
  fail 'database container restarted during the drill'

server_memory_peak_bytes="$(memory_value server memory.peak)"
database_memory_peak_bytes="$(memory_value db memory.peak)"
server_memory_limit_bytes=$((server_memory_max_mib * 1048576))
database_memory_limit_bytes=$((database_memory_max_mib * 1048576))
((server_memory_peak_bytes <= server_memory_limit_bytes)) ||
  fail "server cgroup peak $(format_mib "$server_memory_peak_bytes") MiB exceeded ${server_memory_max_mib} MiB"
((database_memory_peak_bytes <= database_memory_limit_bytes)) ||
  fail "database cgroup peak $(format_mib "$database_memory_peak_bytes") MiB exceeded ${database_memory_max_mib} MiB"

database_size_bytes="$(database_scalar "
  SELECT pg_database_size(current_database())")"
total_seconds=$(( $(date +%s) - start_seconds ))

docker compose down --volumes --remove-orphans >/dev/null
if docker ps -a --quiet \
  --filter "label=com.docker.compose.project=$project_name" |
  grep -q .; then
  fail "project $project_name left containers behind"
fi
if docker volume ls --quiet \
  --filter "label=com.docker.compose.project=$project_name" |
  grep -q .; then
  fail "project $project_name left volumes behind"
fi
rm -rf "$work_dir"
cleaned=1
trap - EXIT

printf '%s\n' \
  'Household load verification passed' \
  "mode=$mode" \
  "project=$project_name" \
  "observations=$actual_samples" \
  "historical_baseline=$baseline_samples" \
  "offline_burst=$actual_burst" \
  "offline_burst_days=$burst_days" \
  "users=$user_count" \
  "jobs_per_pass=$user_count" \
  "derived_counts=$counts_after" \
  "raw_checksum=$raw_checksum_after" \
  "derived_checksum=$derived_checksum_after" \
  "compose_ready_seconds=$compose_ready_seconds" \
  "seed_seconds=$seed_seconds" \
  "first_catch_up_seconds=$first_catch_up_seconds" \
  "determinism_replay_seconds=$replay_seconds" \
  "total_seconds=$total_seconds" \
  "server_memory_start_mib=$(format_mib "$server_memory_start_bytes")" \
  "server_memory_peak_mib=$(format_mib "$server_memory_peak_bytes")" \
  "server_memory_limit_mib=$server_memory_max_mib" \
  "database_memory_start_mib=$(format_mib "$database_memory_start_bytes")" \
  "database_memory_peak_mib=$(format_mib "$database_memory_peak_bytes")" \
  "database_memory_limit_mib=$database_memory_max_mib" \
  "database_size_mib=$(format_mib "$database_size_bytes")" \
  'oom_killed=false' \
  'container_restarts=0' \
  'cleanup=complete'
