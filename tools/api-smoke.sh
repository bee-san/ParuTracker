#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

base_url="${PARUTRACKER_BASE_URL:-http://127.0.0.1:8080}"
export PARUTRACKER_BOOTSTRAP_ADMIN_SECRET="${PARUTRACKER_BOOTSTRAP_ADMIN_SECRET:-62f014b7a4e93d8c51a06fcb782de34590ab1c2d3e4f56789abcde0123456789}"
export PARUTRACKER_DB_PASSWORD="${PARUTRACKER_DB_PASSWORD:-compose-verification-database-password}"

fail() {
  printf 'api smoke test failed: %s\n' "$*" >&2
  exit 1
}

assert_json() {
  local document="$1"
  local expression="$2"
  local message="$3"
  jq --exit-status "$expression" <<<"$document" >/dev/null || fail "$message"
}

assert_json_arg() {
  local document="$1"
  local name="$2"
  local value="$3"
  local expression="$4"
  local message="$5"
  jq --exit-status --arg "$name" "$value" "$expression" <<<"$document" >/dev/null ||
    fail "$message"
}

create_enrollment() {
  local display_name="$1"
  docker compose exec -T server /app/parutracker admin enrollment create \
    --display-name "$display_name" \
    --timezone UTC \
    --ttl 15m
}

exchange_enrollment() {
  local code="$1"
  local device_name="$2"
  jq -n \
    --arg code "$code" \
    --arg device_name "$device_name" \
    '{code: $code, device_name: $device_name, platform: "android", app_version: "0.1.0"}' |
    curl --fail --silent --show-error \
      -H 'Content-Type: application/json' \
      --data-binary @- \
      "$base_url/api/v1/enrollments/exchange"
}

authenticated_json() {
  local method="$1"
  local token="$2"
  local path="$3"
  local body="${4:-}"
  local content_type="application/json"
  if [[ "$method" == "PATCH" ]]; then
    content_type="application/merge-patch+json"
  fi
  if [[ -n "$body" ]]; then
    curl --fail --silent --show-error \
      -X "$method" \
      -H "Authorization: Bearer $token" \
      -H "Content-Type: $content_type" \
      --data-binary "$body" \
      "$base_url$path"
  else
    curl --fail --silent --show-error \
      -X "$method" \
      -H "Authorization: Bearer $token" \
      "$base_url$path"
  fi
}

upload_batch() {
  local token="$1"
  local idempotency_key="$2"
  local body="$3"
  curl --fail --silent --show-error \
    -H "Authorization: Bearer $token" \
    -H 'Content-Type: application/json' \
    -H "Idempotency-Key: $idempotency_key" \
    --data-binary "$body" \
    "$base_url/api/v1/samples:batch"
}

server_info="$(curl --fail --silent --show-error "$base_url/api/v1/server-info")"
assert_json "$server_info" '.name == "ParuTracker" and .supported_api_versions == ["v1"]' \
  "server info is incomplete"

unauthorized_status="$(
  curl --silent --output /dev/null --write-out '%{http_code}' \
    "$base_url/api/v1/circles"
)"
[[ "$unauthorized_status" == "401" ]] || fail "circles accepted an unauthenticated request"

alice_enrollment="$(create_enrollment 'Alice Smoke')"
bob_enrollment="$(create_enrollment 'Bob Smoke')"
outsider_enrollment="$(create_enrollment 'Outsider Smoke')"

alice_exchange="$(exchange_enrollment "$(jq -r .code <<<"$alice_enrollment")" 'Alice Phone')"
bob_exchange="$(exchange_enrollment "$(jq -r .code <<<"$bob_enrollment")" 'Bob Phone')"
outsider_exchange="$(exchange_enrollment "$(jq -r .code <<<"$outsider_enrollment")" 'Outsider Phone')"

alice_token="$(jq -r .device_token <<<"$alice_exchange")"
bob_token="$(jq -r .device_token <<<"$bob_exchange")"
outsider_token="$(jq -r .device_token <<<"$outsider_exchange")"
bob_device_id="$(jq -r .device.id <<<"$bob_exchange")"
bob_user_id="$(jq -r .user.id <<<"$bob_exchange")"

assert_json "$alice_exchange" \
  '.token_type == "Bearer" and .user.display_name == "Alice Smoke" and .device.is_current == true' \
  "Alice enrollment response does not match the contract"

circle="$(
  authenticated_json POST "$alice_token" /api/v1/circles '{"name":"Smoke Household"}'
)"
circle_id="$(jq -r .id <<<"$circle")"
assert_json "$circle" \
  '.name == "Smoke Household" and .membership.role == "owner" and .membership.sharing_enabled == false' \
  "circle creation or default consent state is wrong"

outsider_status="$(
  curl --silent --output /dev/null --write-out '%{http_code}' \
    -H "Authorization: Bearer $outsider_token" \
    "$base_url/api/v1/circles/$circle_id"
)"
[[ "$outsider_status" == "404" ]] ||
  fail "outsider read returned HTTP $outsider_status"

expires_at="$(date -u -d '+1 hour' '+%Y-%m-%dT%H:%M:%SZ')"
invitation_body="$(jq -n --arg expires_at "$expires_at" '{expires_at: $expires_at, max_uses: 2}')"
created_invitation="$(
  authenticated_json POST "$alice_token" \
    "/api/v1/circles/$circle_id/invitations" "$invitation_body"
)"
invitation_id="$(jq -r .invitation.id <<<"$created_invitation")"
invitation_token="$(jq -r .invitation_token <<<"$created_invitation")"
assert_json "$created_invitation" \
  '.invitation.status == "active" and (.invitation_token | startswith("pti_"))' \
  "invitation creation failed"

invitation_list="$(
  authenticated_json GET "$alice_token" "/api/v1/circles/$circle_id/invitations"
)"
assert_json_arg "$invitation_list" token "$invitation_token" \
  '(.data | length) == 1 and (tostring | contains($token) | not)' \
  "invitation list leaked the plaintext token"

preview_body="$(jq -n --arg invitation_token "$invitation_token" '{invitation_token: $invitation_token}')"
preview="$(
  authenticated_json POST "$bob_token" /api/v1/invitations/preview "$preview_body"
)"
assert_json_arg "$preview" circle_id "$circle_id" \
  '.circle_id == $circle_id and .circle_name == "Smoke Household"' \
  "invitation preview is wrong"

join_body="$(
  jq -n --arg invitation_token "$invitation_token" \
    '{invitation_token: $invitation_token, sharing_enabled: false}'
)"
joined="$(authenticated_json POST "$bob_token" /api/v1/invitations/join "$join_body")"
assert_json "$joined" \
  '.membership.role == "member" and .membership.sharing_enabled == false and .membership.sharing_started_at == null' \
  "joining implicitly enabled sharing"

sharing_on="$(
  authenticated_json PATCH "$bob_token" \
    "/api/v1/circles/$circle_id/sharing" '{"sharing_enabled":true}'
)"
assert_json "$sharing_on" \
  '.sharing_enabled == true and .sharing_started_at != null' \
  "sharing enable did not create a boundary"

sample_one="$(cat /proc/sys/kernel/random/uuid)"
sample_two="$(cat /proc/sys/kernel/random/uuid)"
sample_three="$(cat /proc/sys/kernel/random/uuid)"
captured_one="$(date -u '+%Y-%m-%dT%H:%M:%SZ')"
captured_two="$(date -u -d '+1 second' '+%Y-%m-%dT%H:%M:%SZ')"
captured_three="$(date -u -d '+2 seconds' '+%Y-%m-%dT%H:%M:%SZ')"
sequence_base="$(date -u '+%s')"
batch="$(
  jq -n \
    --arg id1 "$sample_one" \
    --arg id2 "$sample_two" \
    --arg id3 "$sample_three" \
    --arg captured1 "$captured_one" \
    --arg captured2 "$captured_two" \
    --arg captured3 "$captured_three" \
    --argjson sequence "$sequence_base" \
    '{
      samples: [
        {
          id: $id1, sequence_number: $sequence, captured_at: $captured1,
          latitude: 51.50070, longitude: -0.12460, accuracy_m: 6.0,
          speed_mps: 1.35,
          activity: {
            type: "walking", confidence: 0.94,
            source: "client_activity_recognition"
          },
          battery_percent: 81, is_charging: false, is_mock: false,
          provider: "fused", client_timezone: "UTC"
        },
        {
          id: $id2, sequence_number: ($sequence + 1), captured_at: $captured2,
          latitude: 51.50072, longitude: -0.12420, accuracy_m: 5.5,
          speed_mps: 1.40, is_mock: false, provider: "fused"
        },
        {
          id: $id3, sequence_number: ($sequence + 2), captured_at: $captured3,
          latitude: 51.50074, longitude: -0.12380, accuracy_m: 5.0,
          speed_mps: 1.45, is_mock: false, provider: "fused"
        }
      ]
    }'
)"

first_upload="$(upload_batch "$bob_token" 'smoke-batch-key-000001' "$batch")"
assert_json "$first_upload" \
  '(.accepted_ids | length) == 3 and (.duplicate_ids | length) == 0 and (.rejected | length) == 0' \
  "first sample batch was not fully accepted"

replayed_upload="$(upload_batch "$bob_token" 'smoke-batch-key-000001' "$batch")"
assert_json "$replayed_upload" \
  '(.accepted_ids | length) == 3 and (.duplicate_ids | length) == 0' \
  "idempotency-key replay did not return the original result"

duplicate_upload="$(upload_batch "$bob_token" 'smoke-batch-key-000002' "$batch")"
assert_json "$duplicate_upload" \
  '(.accepted_ids | length) == 0 and (.duplicate_ids | length) == 3 and (.rejected | length) == 0' \
  "sample-ID replay was not classified as duplicate"

latest="$(
  authenticated_json GET "$alice_token" \
    "/api/v1/circles/$circle_id/members/latest"
)"
assert_json_arg "$latest" sample_id "$sample_three" \
  '[.data[] | select(.member.display_name == "Bob Smoke")][0]
   | .sharing_enabled == true and .location.sample_id == $sample_id
     and .location.freshness == "fresh"' \
  "authorized latest location is missing or stale"

PARUTRACKER_VIEWER_TOKEN="$alice_token" \
PARUTRACKER_UPLOADER_TOKEN="$bob_token" \
PARUTRACKER_CIRCLE_ID="$circle_id" \
PARUTRACKER_MEMBER_ID="$bob_user_id" \
GOWORK=off go run ./tools/realtime-smoke.go

PARUTRACKER_OWNER_TOKEN="$bob_token" \
PARUTRACKER_OWNER_USER_ID="$bob_user_id" \
PARUTRACKER_OUTSIDER_TOKEN="$outsider_token" \
./tools/worker-e2e.sh

outsider_latest_status="$(
  curl --silent --output /dev/null --write-out '%{http_code}' \
    -H "Authorization: Bearer $outsider_token" \
    "$base_url/api/v1/circles/$circle_id/members/latest"
)"
[[ "$outsider_latest_status" == "404" ]] ||
  fail "outsider latest-location read returned HTTP $outsider_latest_status"

sharing_off="$(
  authenticated_json PATCH "$bob_token" \
    "/api/v1/circles/$circle_id/sharing" '{"sharing_enabled":false}'
)"
assert_json "$sharing_off" \
  '.sharing_enabled == false and .sharing_started_at == null' \
  "sharing pause did not revoke the active boundary"

paused_latest="$(
  authenticated_json GET "$alice_token" \
    "/api/v1/circles/$circle_id/members/latest"
)"
assert_json "$paused_latest" \
  '[.data[] | select(.member.display_name == "Bob Smoke")][0]
   | .sharing_enabled == false and .location == null' \
  "paused member location remained visible"

members="$(authenticated_json GET "$alice_token" "/api/v1/circles/$circle_id/members")"
assert_json "$members" \
  '(.data | length) == 2 and ([.data[].user.display_name] | sort) == ["Alice Smoke","Bob Smoke"]' \
  "circle members are incomplete"

revoke_status="$(
  curl --silent --output /dev/null --write-out '%{http_code}' \
    -X POST \
    -H "Authorization: Bearer $bob_token" \
    "$base_url/api/v1/devices/$bob_device_id/revoke"
)"
[[ "$revoke_status" == "204" ]] || fail "self-revocation returned HTTP $revoke_status"

revoked_status="$(
  curl --silent --output /dev/null --write-out '%{http_code}' \
    -H "Authorization: Bearer $bob_token" \
    "$base_url/api/v1/me"
)"
[[ "$revoked_status" == "401" ]] || fail "revoked token returned HTTP $revoked_status"

authenticated_json DELETE "$alice_token" \
  "/api/v1/circles/$circle_id/invitations/$invitation_id" >/dev/null
authenticated_json DELETE "$alice_token" "/api/v1/circles/$circle_id" >/dev/null

printf 'ParuTracker API smoke test passed\n'
