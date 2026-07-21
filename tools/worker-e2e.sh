#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

base_url="${PARUTRACKER_BASE_URL:?PARUTRACKER_BASE_URL is required}"
owner_token="${PARUTRACKER_OWNER_TOKEN:?PARUTRACKER_OWNER_TOKEN is required}"
owner_user_id="${PARUTRACKER_OWNER_USER_ID:?PARUTRACKER_OWNER_USER_ID is required}"
outsider_token="${PARUTRACKER_OUTSIDER_TOKEN:?PARUTRACKER_OUTSIDER_TOKEN is required}"

temporary_dir="$(mktemp -d)"
chmod 0700 "$temporary_dir"
trap 'rm -rf "$temporary_dir"' EXIT

fail() {
  printf 'worker e2e failed: %s\n' "$*" >&2
  exit 1
}

request_json() {
  local method="$1"
  local token="$2"
  local path="$3"
  local body="${4:-}"
  local content_type="${5:-application/json}"
  local idempotency_key="${6:-}"
  local args=(
    --fail --silent --show-error
    -X "$method"
    -H "Authorization: Bearer $token"
  )
  if [[ -n "$body" ]]; then
    args+=(-H "Content-Type: $content_type" --data-binary "$body")
  fi
  if [[ -n "$idempotency_key" ]]; then
    args+=(-H "Idempotency-Key: $idempotency_key")
  fi
  curl "${args[@]}" "$base_url$path"
}

request_status() {
  local method="$1"
  local token="$2"
  local path="$3"
  local body="${4:-}"
  local content_type="${5:-application/json}"
  local idempotency_key="${6:-}"
  local args=(
    --silent --output /dev/null --write-out '%{http_code}'
    -X "$method"
    -H "Authorization: Bearer $token"
  )
  if [[ -n "$body" ]]; then
    args+=(-H "Content-Type: $content_type" --data-binary "$body")
  fi
  if [[ -n "$idempotency_key" ]]; then
    args+=(-H "Idempotency-Key: $idempotency_key")
  fi
  curl "${args[@]}" "$base_url$path"
}

poll_json() {
  local token="$1"
  local path="$2"
  local expression="$3"
  local description="$4"
  local deadline=$((SECONDS + 30))
  local response
  while ((SECONDS < deadline)); do
    response="$(request_json GET "$token" "$path")"
    if jq --exit-status "$expression" <<<"$response" >/dev/null; then
      printf '%s\n' "$response"
      return 0
    fi
    if jq --exit-status '.status == "failed" or .error != null' \
      <<<"$response" >/dev/null 2>&1; then
      fail "$description entered a failed state: $response"
    fi
    sleep 0.5
  done
  fail "timed out waiting for $description"
}

uuid() {
  cat /proc/sys/kernel/random/uuid
}

today_noon_epoch="$(date -u -d "$(date -u +%F) 12:00:00Z" +%s)"
now_epoch="$(date -u +%s)"
if ((today_noon_epoch > now_epoch - 7200)); then
  base_epoch="$((today_noon_epoch - 86400))"
else
  base_epoch="$today_noon_epoch"
fi
timestamp() {
  date -u -d "@$((base_epoch + $1))" +%Y-%m-%dT%H:%M:%SZ
}

scenario_from="$(timestamp 0)"
scenario_to="$(timestamp 1860)"
scenario_date="$(date -u -d "@$base_epoch" +%F)"
sequence_base="$((now_epoch + 50000))"

sample_ids=()
for _ in {0..9}; do
  sample_ids+=("$(uuid)")
done
ids_json="$(printf '%s\n' "${sample_ids[@]}" | jq --raw-input --slurp 'split("\n")[:-1]')"

batch="$(
  jq -n \
    --argjson ids "$ids_json" \
    --argjson sequence "$sequence_base" \
    --arg t0 "$(timestamp 0)" \
    --arg t1 "$(timestamp 300)" \
    --arg t2 "$(timestamp 600)" \
    --arg t3 "$(timestamp 660)" \
    --arg t4 "$(timestamp 720)" \
    --arg t5 "$(timestamp 780)" \
    --arg t6 "$(timestamp 840)" \
    --arg t7 "$(timestamp 900)" \
    --arg t8 "$(timestamp 1200)" \
    --arg t9 "$(timestamp 1500)" '
    def point($i; $captured; $lat; $lon; $speed; $activity):
      {
        id: $ids[$i],
        sequence_number: ($sequence + $i),
        captured_at: $captured,
        latitude: $lat,
        longitude: $lon,
        accuracy_m: 5.0,
        speed_mps: $speed,
        activity: {
          type: $activity,
          confidence: 0.95,
          source: "client_activity_recognition"
        },
        battery_percent: (80 - $i),
        is_charging: false,
        is_mock: false,
        provider: "fused",
        client_timezone: "UTC",
        metadata: {fixture: "worker_e2e"}
      };
    [
      point(6; $t6; 51.50000; -0.11620; 1.2; "walking"),
      point(0; $t0; 51.50000; -0.12000; 0.0; "still"),
      point(4; $t4; 51.50000; -0.11820; 1.2; "walking"),
      point(1; $t1; 51.50001; -0.12001; 0.0; "still"),
      point(8; $t8; 51.50001; -0.11521; 0.0; "still"),
      point(2; $t2; 51.49999; -0.11999; 0.0; "still"),
      point(5; $t5; 51.50000; -0.11720; 1.2; "walking"),
      point(3; $t3; 51.50000; -0.11920; 1.2; "walking"),
      point(9; $t9; 51.49999; -0.11519; 0.0; "still"),
      point(7; $t7; 51.50000; -0.11520; 0.0; "still")
    ] | {samples: .}'
)"

upload="$(
  request_json POST "$owner_token" /api/v1/samples:batch "$batch" \
    application/json worker-e2e-batch-000001
)"
jq --exit-status '
  (.accepted_ids | length) == 10
  and (.duplicate_ids | length) == 0
  and (.rejected | length) == 0
' <<<"$upload" >/dev/null || fail "realistic out-of-order batch was not accepted"

tracks_path="/api/v1/users/$owner_user_id/tracks?from=$scenario_from&to=$scenario_to&limit=100"
tracks="$(poll_json "$owner_token" "$tracks_path" '(.data | length) >= 1' 'derived track')"
track_ids_before="$(jq -c '[.data[].id] | sort' <<<"$tracks")"
track_id="$(jq -r '.data[0].id' <<<"$tracks")"

timeline_path="/api/v1/users/$owner_user_id/timeline?date=$scenario_date&timezone=UTC&limit=100"
timeline="$(
  poll_json "$owner_token" "$timeline_path" \
    'any(.data[]; .type == "journey") and any(.data[]; .type == "visit")' \
    'derived timeline and visit'
)"
visit_id="$(jq -r '[.data[] | select(.type == "visit")][0].visit.id' <<<"$timeline")"
request_json GET "$owner_token" "/api/v1/visits/$visit_id" |
  jq --exit-status --arg id "$visit_id" \
    '.id == $id and .duration_s >= 600' >/dev/null ||
  fail "derived visit is not readable by its owner"

replay="$(
  request_json POST "$owner_token" /api/v1/samples:batch "$batch" \
    application/json worker-e2e-batch-000002
)"
jq --exit-status '
  (.accepted_ids | length) == 0
  and (.duplicate_ids | length) == 10
  and (.rejected | length) == 0
' <<<"$replay" >/dev/null || fail "sample-ID replay was not deterministic"
sleep 1
tracks_after_replay="$(request_json GET "$owner_token" "$tracks_path")"
[[ "$(jq -c '[.data[].id] | sort' <<<"$tracks_after_replay")" == "$track_ids_before" ]] ||
  fail "duplicate replay changed deterministic track IDs"

track="$(request_json GET "$owner_token" "/api/v1/tracks/$track_id")"
segment_id="$(jq -r '.segments[0].id' <<<"$track")"
original_activity="$(jq -r '.segments[0].activity.type' <<<"$track")"
corrected_activity=driving
if [[ "$original_activity" == "driving" ]]; then
  corrected_activity=walking
fi
correction="$(
  request_json PATCH "$owner_token" \
    "/api/v1/track-segments/$segment_id/activity" \
    "{\"activity\":\"$corrected_activity\"}" \
    application/merge-patch+json
)"
jq --exit-status --arg activity "$corrected_activity" \
  '.activity.type == $activity and .activity.corrected == true' \
  <<<"$correction" >/dev/null || fail "activity correction was not applied"

outsider_correction_status="$(
  request_status PATCH "$outsider_token" \
    "/api/v1/track-segments/$segment_id/activity" \
    '{"activity":"cycling"}' application/merge-patch+json
)"
case "$outsider_correction_status" in
  403|404) ;;
  *) fail "outsider correction returned HTTP $outsider_correction_status" ;;
esac

reverted="$(
  request_json DELETE "$owner_token" \
    "/api/v1/track-segments/$segment_id/activity" "" application/json \
    worker-e2e-correction-revert-0001
)"
jq --exit-status --arg activity "$original_activity" \
  '.activity.type == $activity and .activity.corrected == false' \
  <<<"$reverted" >/dev/null || fail "activity correction did not revert"

place="$(
  request_json POST "$owner_token" /api/v1/places \
    '{"name":"Worker E2E Place","category":"other","center":{"latitude":51.5,"longitude":-0.12},"radius_m":75}' \
    application/json worker-e2e-place-000001
)"
place_id="$(jq -r '.id' <<<"$place")"
[[ "$(request_status GET "$outsider_token" "/api/v1/places/$place_id")" == "404" ]] ||
  fail "outsider could read an owned place"

for path in \
  "$tracks_path" \
  "$timeline_path" \
  "/api/v1/tracks/$track_id" \
  "/api/v1/visits/$visit_id"; do
  status="$(request_status GET "$outsider_token" "$path")"
  case "$status" in
    403|404) ;;
    *) fail "outsider history request $path returned HTTP $status" ;;
  esac
done

export_body="$(
  jq -n --arg from "$scenario_from" --arg to "$scenario_to" '{
    format: "json",
    datasets: ["raw_samples", "tracks", "visits", "places", "corrections"],
    from: $from,
    to: $to
  }'
)"
export_job="$(
  request_json POST "$owner_token" /api/v1/exports "$export_body" \
    application/json worker-e2e-export-000001
)"
export_id="$(jq -r '.id' <<<"$export_job")"
export_job="$(
  poll_json "$owner_token" "/api/v1/exports/$export_id" \
    '.status == "completed" and .artifact != null' 'export worker'
)"
[[ "$(request_status GET "$outsider_token" "/api/v1/exports/$export_id")" == "404" ]] ||
  fail "outsider could read an owned export"
[[ "$(request_status GET "$outsider_token" "/api/v1/exports/$export_id/download")" == "404" ]] ||
  fail "outsider could download an owned export"

curl --fail --silent --show-error \
  -H "Authorization: Bearer $owner_token" \
  --dump-header "$temporary_dir/export.headers" \
  --output "$temporary_dir/export.json" \
  "$base_url/api/v1/exports/$export_id/download"
expected_export_sha="$(jq -r '.artifact.sha256' <<<"$export_job")"
actual_export_sha="$(sha256sum "$temporary_dir/export.json" | awk '{print $1}')"
[[ "$actual_export_sha" == "$expected_export_sha" ]] ||
  fail "downloaded export SHA-256 does not match metadata"
jq --exit-status --argjson count 10 '
  .format == "parutracker-export-v1"
  and (.datasets.raw_samples | length) == $count
  and (.datasets.tracks | length) >= 1
  and (.datasets.visits | length) >= 1
  and (.datasets.places | length) >= 1
  and (.datasets.corrections | length) >= 1
' "$temporary_dir/export.json" >/dev/null ||
  fail "downloaded export does not contain the requested derived datasets"

request_json DELETE "$owner_token" "/api/v1/exports/$export_id" "" \
  application/json worker-e2e-export-delete-0001 >/dev/null
deleted_export_status="$(
  request_status GET "$owner_token" "/api/v1/exports/$export_id/download"
)"
case "$deleted_export_status" in
  404|409|410) ;;
  *) fail "deleted export artifact remained downloadable (HTTP $deleted_export_status)" ;;
esac

delete_from="$(timestamp 1170)"
delete_to="$(timestamp 1230)"
delete_scope="$(jq -n --arg from "$delete_from" --arg to "$delete_to" \
  '{scope:"range", from:$from, to:$to}')"
preview="$(
  request_json POST "$owner_token" \
    /api/v1/me/location-data/deletion-preview "$delete_scope"
)"
jq --exit-status '
  .counts.raw_samples == 1
  and .rebuild_required == true
  and (.warnings | index("Existing backups are not modified.") != null)
' <<<"$preview" >/dev/null || fail "range deletion preview is incomplete"
preview_token="$(jq -r '.preview_token' <<<"$preview")"
execute_body="$(
  jq -n --arg token "$preview_token" --argjson scope "$delete_scope" '{
    preview_token: $token,
    scope: $scope,
    confirmation: "DELETE"
  }'
)"
outsider_delete_status="$(
  request_status DELETE "$outsider_token" /api/v1/me/location-data \
    "$execute_body" application/json worker-e2e-outsider-delete-01
)"
case "$outsider_delete_status" in
  404|410) ;;
  *) fail "outsider deletion execution returned HTTP $outsider_delete_status" ;;
esac

deletion_job="$(
  request_json DELETE "$owner_token" /api/v1/me/location-data \
    "$execute_body" application/json worker-e2e-range-delete-0001
)"
deletion_id="$(jq -r '.id' <<<"$deletion_job")"
[[ "$(request_status GET "$outsider_token" \
  "/api/v1/me/location-data/deletions/$deletion_id")" == "404" ]] ||
  fail "outsider could read an owned deletion job"
deletion_job="$(
  poll_json "$owner_token" \
    "/api/v1/me/location-data/deletions/$deletion_id" \
    '.status == "completed" and .deleted_counts.raw_samples == 1' \
    'range deletion and derivation rebuild'
)"

poll_json "$owner_token" "$tracks_path" \
  '(.data | length) >= 1' 'post-deletion rebuilt track' >/dev/null
poll_json "$owner_token" "$timeline_path" \
  'any(.data[]; .type == "journey") and any(.data[]; .type == "visit")' \
  'post-deletion rebuilt timeline' >/dev/null

post_export_body="$(
  jq -n --arg from "$scenario_from" --arg to "$scenario_to" '{
    format: "json",
    datasets: ["raw_samples"],
    from: $from,
    to: $to
  }'
)"
post_export="$(
  request_json POST "$owner_token" /api/v1/exports "$post_export_body" \
    application/json worker-e2e-export-000002
)"
post_export_id="$(jq -r '.id' <<<"$post_export")"
post_export="$(
  poll_json "$owner_token" "/api/v1/exports/$post_export_id" \
    '.status == "completed" and .artifact != null' 'post-deletion export'
)"
curl --fail --silent --show-error \
  -H "Authorization: Bearer $owner_token" \
  --output "$temporary_dir/post-export.json" \
  "$base_url/api/v1/exports/$post_export_id/download"
jq --exit-status --arg deleted_id "${sample_ids[8]}" '
  (.datasets.raw_samples | length) == 9
  and ([.datasets.raw_samples[].id] | index($deleted_id)) == null
' "$temporary_dir/post-export.json" >/dev/null ||
  fail "range deletion did not remove exactly the selected raw sample"
request_json DELETE "$owner_token" "/api/v1/exports/$post_export_id" "" \
  application/json worker-e2e-export-delete-0002 >/dev/null

printf 'Worker E2E passed: samples=10 track=%s visit=%s deletion=%s export_sha256=%s\n' \
  "$track_id" "$visit_id" "$deletion_id" "$actual_export_sha"
