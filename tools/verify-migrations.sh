#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

project_name="${PARUTRACKER_MIGRATION_PROJECT:-parutracker-migrations-$$}"
work_dir="$(mktemp -d)"
chmod 0700 "$work_dir"
migration_dir="$work_dir/migrations"
mkdir -m 0755 "$migration_dir"

export COMPOSE_PROJECT_NAME="$project_name"
export PARUTRACKER_BOOTSTRAP_ADMIN_SECRET="${PARUTRACKER_BOOTSTRAP_ADMIN_SECRET:-84b236d9c60b5fae73c28bed904f056712cd3e4f5a6b789cdef0123456789abc}"
export PARUTRACKER_DB_PASSWORD="${PARUTRACKER_DB_PASSWORD:-migration-verification-database-password}"
export PARUTRACKER_IMAGE="${PARUTRACKER_IMAGE:-parutracker/server:migration-verify}"
export PARUTRACKER_VERSION="${PARUTRACKER_VERSION:-0.1.0-migration-verify}"
export PARUTRACKER_VCS_REF="${PARUTRACKER_VCS_REF:-local-migration-verification}"

cleanup() {
  status=$?
  if ((status != 0)); then
    docker compose logs --no-color >&2 2>/dev/null || true
    sed -n '1,240p' "$work_dir"/*.log >&2 2>/dev/null || true
  fi
  docker compose down --volumes --remove-orphans >/dev/null 2>&1 || true
  rm -rf "$work_dir"
  return "$status"
}
trap cleanup EXIT

cp server/db/migrations/*.sql "$migration_dir/"
last_name="$(
  find "$migration_dir" -maxdepth 1 -type f -name '*.sql' -printf '%f\n' |
    sort |
    tail -n 1
)"
last_version_text="${last_name%%_*}"
last_version="$((10#$last_version_text))"
lock_version="$((last_version + 1))"
retry_version="$((last_version + 2))"

cat >"$migration_dir/$(printf '%06d_lock_probe.sql' "$lock_version")" <<'SQL'
-- +goose Up
SELECT pg_sleep(3);
CREATE TABLE migration_lock_probe (
    id integer PRIMARY KEY,
    applied_at timestamptz NOT NULL DEFAULT now()
);
SQL
chmod 0644 "$migration_dir"/*.sql

compose_admin() {
  local display_name="$1"
  docker compose run --rm --no-deps \
    --volume "$migration_dir:/test-migrations:ro" \
    --env PARUTRACKER_MIGRATIONS_DIR=/test-migrations \
    server admin enrollment create \
    --display-name "$display_name" --timezone UTC --ttl 15m
}

database_scalar() {
  docker compose exec -T db psql -XAt \
    --set ON_ERROR_STOP=1 \
    --username parutracker --dbname parutracker \
    --command "$1"
}

docker compose build server
docker compose up -d --wait db

compose_admin "Migration Lock One" >"$work_dir/one.json" 2>"$work_dir/one.log" &
first_pid=$!
sleep 0.25
compose_admin "Migration Lock Two" >"$work_dir/two.json" 2>"$work_dir/two.log" &
second_pid=$!

wait "$first_pid"
wait "$second_pid"
jq --exit-status '.code | length > 0' "$work_dir/one.json" >/dev/null
jq --exit-status '.code | length > 0' "$work_dir/two.json" >/dev/null
[[ "$(database_scalar "
  SELECT count(*)
  FROM parutracker_schema_migrations
  WHERE version = $lock_version")" -eq 1 ]]
[[ "$(database_scalar "
  SELECT count(*)
  FROM users
  WHERE display_name IN ('Migration Lock One', 'Migration Lock Two')")" -eq 2 ]]
[[ "$(database_scalar "
  SELECT count(*)
  FROM pg_catalog.pg_class
  WHERE oid = to_regclass('public.migration_lock_probe')")" -eq 1 ]]

retry_path="$migration_dir/$(printf '%06d_interrupted_retry.sql' "$retry_version")"
cat >"$retry_path" <<'SQL'
-- +goose Up
CREATE TABLE migration_retry_probe (id integer PRIMARY KEY);
SELECT 1 / 0;
SQL
chmod 0644 "$retry_path"
if compose_admin "Interrupted Migration" \
  >"$work_dir/interrupted.json" 2>"$work_dir/interrupted.log"; then
  printf 'the deliberately failing migration unexpectedly succeeded\n' >&2
  exit 1
fi
[[ "$(database_scalar "
  SELECT count(*)
  FROM parutracker_schema_migrations
  WHERE version = $retry_version")" -eq 0 ]]
[[ "$(database_scalar "
  SELECT count(*)
  FROM pg_catalog.pg_class
  WHERE oid = to_regclass('public.migration_retry_probe')")" -eq 0 ]]

cat >"$retry_path" <<'SQL'
-- +goose Up
CREATE TABLE migration_retry_probe (
    id integer PRIMARY KEY,
    recovered_at timestamptz NOT NULL DEFAULT now()
);
SQL
chmod 0644 "$retry_path"
compose_admin "Migration Retry" >"$work_dir/retry.json" 2>"$work_dir/retry.log"
jq --exit-status '.code | length > 0' "$work_dir/retry.json" >/dev/null
[[ "$(database_scalar "
  SELECT count(*)
  FROM parutracker_schema_migrations
  WHERE version = $retry_version")" -eq 1 ]]
[[ "$(database_scalar "
  SELECT count(*)
  FROM pg_catalog.pg_class
  WHERE oid = to_regclass('public.migration_retry_probe')")" -eq 1 ]]

printf 'Migration verification passed: lock_version=%s retry_version=%s concurrent_migrators=2\n' \
  "$lock_version" "$retry_version"
