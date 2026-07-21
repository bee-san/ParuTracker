#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

project_name="${PARUTRACKER_VERIFY_PROJECT:-parutracker-verify-$$}"
export COMPOSE_PROJECT_NAME="$project_name"
export PARUTRACKER_BOOTSTRAP_ADMIN_SECRET="${PARUTRACKER_BOOTSTRAP_ADMIN_SECRET:-62f014b7a4e93d8c51a06fcb782de34590ab1c2d3e4f56789abcde0123456789}"
export PARUTRACKER_DB_PASSWORD="${PARUTRACKER_DB_PASSWORD:-compose-verification-database-password}"
export PARUTRACKER_HOST_PORT="${PARUTRACKER_HOST_PORT:-8080}"
export PARUTRACKER_BASE_URL="${PARUTRACKER_BASE_URL:-http://127.0.0.1:${PARUTRACKER_HOST_PORT}}"
export PARUTRACKER_IMAGE="${PARUTRACKER_IMAGE:-parutracker/server:compose-verify}"
export PARUTRACKER_VERSION="${PARUTRACKER_VERSION:-0.1.0-compose-verify}"
export PARUTRACKER_VCS_REF="${PARUTRACKER_VCS_REF:-local-compose-verification}"

cleanup() {
  status=$?
  if ((status != 0)); then
    docker compose logs --no-color >&2 2>/dev/null || true
  fi
  docker compose down --volumes --remove-orphans >/dev/null 2>&1 || true
  return "$status"
}
trap cleanup EXIT

config_json="$(docker compose config --format json)"
jq --exit-status '
  (.services.db.ports // []) == []
  and .services.server.read_only == true
  and .services.server.user == "10001:10001"
  and (.services.server.environment.PARUTRACKER_EXPORT_DIR
    == "/var/lib/parutracker/exports")
  and (.services.server.environment.PARUTRACKER_GEOCODER_PROVIDER
    == "photon")
  and any(
    .services.server.volumes[];
    .type == "volume"
      and .target == "/var/lib/parutracker/exports"
      and .read_only != true
  )
  and .networks.backend.internal == true
' <<<"$config_json" >/dev/null

docker compose up -d --build --wait

curl --fail --silent --show-error "${PARUTRACKER_BASE_URL}/healthz" >/dev/null
curl --fail --silent --show-error "${PARUTRACKER_BASE_URL}/readyz" >/dev/null

server_id="$(docker compose ps --quiet server)"
db_id="$(docker compose ps --quiet db)"
runtime_json="$(docker inspect "$server_id" "$db_id")"
jq --exit-status '
  .[0] as $server
  | .[1] as $db
  | $server.Config.User == "10001:10001"
    and $server.HostConfig.ReadonlyRootfs == true
    and ($server.HostConfig.CapDrop | index("ALL") != null)
    and ($server.HostConfig.SecurityOpt | index("no-new-privileges:true") != null)
    and any(
      $server.Mounts[];
      .Destination == "/var/lib/parutracker/exports"
        and .Type == "volume"
        and .RW == true
    )
    and (($db.NetworkSettings.Ports["5432/tcp"] // null) == null)
' <<<"$runtime_json" >/dev/null

[[ "$(docker compose exec -T server id -u)" == "10001" ]]
[[ "$(docker compose exec -T server id -g)" == "10001" ]]
docker compose exec -T server sh -eu -c '
  if touch /root-filesystem-must-remain-read-only 2>/dev/null; then
    rm -f /root-filesystem-must-remain-read-only
    exit 1
  fi
  test -w /var/lib/parutracker/exports
  touch /var/lib/parutracker/exports/.write-probe
  rm /var/lib/parutracker/exports/.write-probe
'

version="$(docker compose exec -T server /app/parutracker version)"
[[ "$version" == "$PARUTRACKER_VERSION" ]]

migration_count="$(
  docker compose exec -T db psql -XAt \
    --username parutracker --dbname parutracker \
    --command 'SELECT count(*) FROM parutracker_schema_migrations'
)"
expected_migrations="$(find server/db/migrations -maxdepth 1 -type f -name '*.sql' | wc -l)"
[[ "$migration_count" -eq "$expected_migrations" ]]

./tools/run-e2e.sh

user_count_before="$(
  docker compose exec -T db psql -XAt \
    --username parutracker --dbname parutracker \
    --command 'SELECT count(*) FROM users'
)"
restart_started_at="$(docker inspect --format '{{.State.StartedAt}}' "$server_id")"
restart_requested_at="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
docker compose restart --timeout 30 server
docker compose up -d --wait --no-recreate server

server_id="$(docker compose ps --quiet server)"
new_started_at="$(docker inspect --format '{{.State.StartedAt}}' "$server_id")"
[[ "$new_started_at" != "$restart_started_at" ]]
curl --fail --silent --show-error "${PARUTRACKER_BASE_URL}/healthz" >/dev/null
curl --fail --silent --show-error "${PARUTRACKER_BASE_URL}/readyz" >/dev/null
docker compose logs --no-color --since "$restart_requested_at" server |
  grep -F '"msg":"server stopped"' >/dev/null

user_count_after="$(
  docker compose exec -T db psql -XAt \
    --username parutracker --dbname parutracker \
    --command 'SELECT count(*) FROM users'
)"
[[ "$user_count_after" == "$user_count_before" ]]

if docker compose logs --no-color |
  grep -F -e "$PARUTRACKER_BOOTSTRAP_ADMIN_SECRET" -e "$PARUTRACKER_DB_PASSWORD" >/dev/null; then
  printf 'Compose logs contain a verification credential\n' >&2
  exit 1
fi

printf 'Compose verification passed: project=%s port=%s migrations=%s restart=%s\n' \
  "$project_name" "$PARUTRACKER_HOST_PORT" "$migration_count" "$new_started_at"
