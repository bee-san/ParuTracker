#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

for command in docker jq sha256sum; do
  command -v "$command" >/dev/null 2>&1 || {
    printf '%s is required\n' "$command" >&2
    exit 1
  }
done

project_name="${PARUTRACKER_BACKUP_PROJECT:-parutracker-backup-$$}"
work_dir="$(mktemp -d)"
chmod 0700 "$work_dir"
previous_dir="$work_dir/previous-migrations"
failed_dir="$work_dir/failed-migrations"
mkdir -m 0755 "$previous_dir" "$failed_dir"

export COMPOSE_PROJECT_NAME="$project_name"
export PARUTRACKER_BOOTSTRAP_ADMIN_SECRET="${PARUTRACKER_BOOTSTRAP_ADMIN_SECRET:-73a125c8b5fa4e9d62b17adc893ef45601bc2d3e4f5a6789bcdef0123456789a}"
export PARUTRACKER_DB_PASSWORD="${PARUTRACKER_DB_PASSWORD:-backup-verification-database-password}"
export PARUTRACKER_HOST_PORT="${PARUTRACKER_BACKUP_HOST_PORT:-18081}"
export PARUTRACKER_IMAGE="${PARUTRACKER_IMAGE:-parutracker/server:backup-verify}"
export PARUTRACKER_VERSION="${PARUTRACKER_VERSION:-0.1.0-backup-verify}"
export PARUTRACKER_VCS_REF="${PARUTRACKER_VCS_REF:-local-backup-verification}"

cleanup() {
  status=$?
  if ((status != 0)); then
    docker compose logs --no-color >&2 2>/dev/null || true
  fi
  docker rm -f "${project_name}-backup" "${project_name}-restore" \
    >/dev/null 2>&1 || true
  docker compose down --volumes --remove-orphans >/dev/null 2>&1 || true
  rm -rf "$work_dir"
  return "$status"
}
trap cleanup EXIT

mapfile -t migrations < <(
  find server/db/migrations -maxdepth 1 -type f -name '*.sql' | sort
)
if ((${#migrations[@]} < 2)); then
  printf 'at least two versioned migrations are required for an upgrade test\n' >&2
  exit 1
fi

current_migration="${migrations[-1]}"
current_name="$(basename "$current_migration")"
current_version_text="${current_name%%_*}"
current_version="$((10#$current_version_text))"
previous_migration="${migrations[-2]}"
previous_name="$(basename "$previous_migration")"
previous_version_text="${previous_name%%_*}"
previous_version="$((10#$previous_version_text))"

for migration in "${migrations[@]:0:${#migrations[@]}-1}"; do
  cp "$migration" "$previous_dir/"
  cp "$migration" "$failed_dir/"
done
cat >"$failed_dir/$(printf '%06d_interruption_probe.sql' "$current_version")" <<'SQL'
-- +goose Up
CREATE TABLE migration_interruption_probe (id integer PRIMARY KEY);
SELECT pg_sleep(1);
SELECT 1 / 0;
SQL
chmod 0644 "$previous_dir"/*.sql "$failed_dir"/*.sql

compose_run_with_migrations() {
  local directory="$1"
  shift
  docker compose run --rm --no-deps \
    --volume "$directory:/test-migrations:ro" \
    --env PARUTRACKER_MIGRATIONS_DIR=/test-migrations \
    server "$@"
}

database_scalar() {
  docker compose exec -T db psql -XAt \
    --set ON_ERROR_STOP=1 \
    --username parutracker --dbname parutracker \
    --command "$1"
}

database_fingerprint() {
  local output="$1"
  local table count checksum
  : >"$output"
  while IFS= read -r table; do
    [[ "$table" =~ ^[a-z0-9_]+$ ]] || {
      printf 'unexpected table name %q\n' "$table" >&2
      exit 1
    }
    count="$(database_scalar "SELECT count(*) FROM public.\"$table\"")"
    checksum="$(
      docker compose exec -T db psql -X \
        --set ON_ERROR_STOP=1 \
        --username parutracker --dbname parutracker \
        --command "COPY (
          SELECT to_jsonb(t)::text
          FROM public.\"$table\" AS t
          ORDER BY to_jsonb(t)::text
        ) TO STDOUT" |
        sha256sum |
        awk '{print $1}'
    )"
    printf '%s\t%s\t%s\n' "$table" "$count" "$checksum" >>"$output"
  done < <(
    database_scalar "
      SELECT tablename
      FROM pg_catalog.pg_tables
      WHERE schemaname = 'public'
      ORDER BY tablename"
  )
}

docker compose build server
docker compose up -d --wait db

compose_run_with_migrations "$previous_dir" admin enrollment create \
  --display-name "Backup Seed One" --timezone UTC --ttl 15m \
  >"$work_dir/seed-one.json"
compose_run_with_migrations "$previous_dir" admin enrollment create \
  --display-name "Backup Seed Two" --timezone UTC --ttl 15m \
  >"$work_dir/seed-two.json"
jq --exit-status '.code | length > 0' "$work_dir/seed-one.json" >/dev/null
jq --exit-status '.code | length > 0' "$work_dir/seed-two.json" >/dev/null

[[ "$(database_scalar 'SELECT max(version) FROM parutracker_schema_migrations')" -eq "$previous_version" ]]
database_fingerprint "$work_dir/before.tsv"
before_fingerprint="$(sha256sum "$work_dir/before.tsv" | awk '{print $1}')"
seed_user_ids="$(
  database_scalar "
    SELECT string_agg(id::text, ',' ORDER BY id)
    FROM users
    WHERE display_name IN ('Backup Seed One', 'Backup Seed Two')"
)"

backup_container="${project_name}-backup"
docker compose run --name "$backup_container" --no-deps \
  --volume "$previous_dir:/test-migrations:ro" \
  --env PARUTRACKER_MIGRATIONS_DIR=/test-migrations \
  server admin backup \
  --output /var/lib/parutracker/exports/parutracker.dump \
  >"$work_dir/backup-command.json"
docker cp \
  "$backup_container:/var/lib/parutracker/exports/parutracker.dump" \
  "$work_dir/parutracker.dump"
docker cp \
  "$backup_container:/var/lib/parutracker/exports/parutracker.dump.manifest.json" \
  "$work_dir/parutracker.dump.manifest.json"
docker rm "$backup_container" >/dev/null

dump_sha256="$(sha256sum "$work_dir/parutracker.dump" | awk '{print $1}')"
jq --exit-status \
  --arg version "$PARUTRACKER_VERSION" \
  --arg sha256 "$dump_sha256" '
    .format == "postgresql-custom-v1"
    and .application_version == $version
    and .sha256 == $sha256
    and (.created_at | type == "string" and length > 0)
  ' "$work_dir/parutracker.dump.manifest.json" >/dev/null
jq --exit-status \
  --arg sha256 "$dump_sha256" \
  '.sha256 == $sha256' "$work_dir/backup-command.json" >/dev/null

docker cp "$work_dir/parutracker.dump" "$(docker compose ps -q db):/tmp/parutracker.dump"
docker compose exec -T db pg_restore --list /tmp/parutracker.dump >/dev/null
docker compose exec -T db rm -f /tmp/parutracker.dump

postgres_version="$(database_scalar 'SHOW server_version')"
postgis_version="$(database_scalar 'SELECT postgis_lib_version()')"
jq -n \
  --arg application_version "$PARUTRACKER_VERSION" \
  --argjson schema_version "$previous_version" \
  --arg postgres_version "$postgres_version" \
  --arg postgis_version "$postgis_version" \
  --arg dump_sha256 "$dump_sha256" \
  --arg data_fingerprint "$before_fingerprint" \
  '{
    application_version: $application_version,
    schema_version: $schema_version,
    postgres_version: $postgres_version,
    postgis_version: $postgis_version,
    dump_sha256: $dump_sha256,
    data_fingerprint: $data_fingerprint
  }' >"$work_dir/verification.json"

docker compose down --volumes --remove-orphans
if docker volume ls --format '{{.Name}}' | grep -F "${project_name}_" >/dev/null; then
  printf 'the destructive phase left a project volume behind\n' >&2
  exit 1
fi

docker compose up -d --wait db
docker compose exec -T db dropdb \
  --username parutracker \
  --maintenance-db postgres \
  --force \
  parutracker
docker compose exec -T db createdb \
  --username parutracker \
  --maintenance-db postgres \
  --owner parutracker \
  --template template0 \
  parutracker
[[ "$(database_scalar "
  SELECT count(*)
  FROM pg_catalog.pg_tables
  WHERE schemaname = 'public'")" -eq 0 ]]
[[ "$(database_scalar "
  SELECT count(*)
  FROM pg_catalog.pg_class
  WHERE oid = to_regclass('public.parutracker_schema_migrations')")" -eq 0 ]]

restore_container="${project_name}-restore"
docker compose run -d --name "$restore_container" --no-deps \
  --entrypoint sh server -c 'sleep 300' >/dev/null

copy_to_restore_container() {
  local source="$1"
  local destination="$2"
  docker exec -i "$restore_container" sh -eu -c '
    umask 077
    cat >"$1"
  ' sh "$destination" <"$source"
}

cp "$work_dir/parutracker.dump" "$work_dir/tampered.dump"
printf 'tampered' >>"$work_dir/tampered.dump"
cp "$work_dir/parutracker.dump.manifest.json" \
  "$work_dir/tampered.dump.manifest.json"
copy_to_restore_container "$work_dir/tampered.dump" \
  /var/lib/parutracker/exports/tampered.dump
copy_to_restore_container "$work_dir/tampered.dump.manifest.json" \
  /var/lib/parutracker/exports/tampered.dump.manifest.json
if docker exec "$restore_container" /app/parutracker admin restore \
  --input /var/lib/parutracker/exports/tampered.dump \
  --confirm-fresh-database >/dev/null 2>&1; then
  printf 'restore accepted a dump whose SHA-256 did not match the manifest\n' >&2
  exit 1
fi
[[ "$(database_scalar "
  SELECT count(*)
  FROM pg_catalog.pg_tables
  WHERE schemaname = 'public'")" -eq 0 ]]

copy_to_restore_container "$work_dir/parutracker.dump" \
  /var/lib/parutracker/exports/parutracker.dump
copy_to_restore_container "$work_dir/parutracker.dump.manifest.json" \
  /var/lib/parutracker/exports/parutracker.dump.manifest.json
docker exec "$restore_container" /app/parutracker admin restore \
  --input /var/lib/parutracker/exports/parutracker.dump \
  --confirm-fresh-database
docker rm -f "$restore_container" >/dev/null

database_fingerprint "$work_dir/after.tsv"
after_fingerprint="$(sha256sum "$work_dir/after.tsv" | awk '{print $1}')"
diff --unified "$work_dir/before.tsv" "$work_dir/after.tsv"
[[ "$after_fingerprint" == "$before_fingerprint" ]]

if compose_run_with_migrations "$failed_dir" admin enrollment create \
  --display-name "Must Not Exist" --timezone UTC --ttl 15m \
  >"$work_dir/interrupted.out" 2>&1; then
  printf 'the deliberately failing migration unexpectedly succeeded\n' >&2
  exit 1
fi
[[ "$(database_scalar 'SELECT max(version) FROM parutracker_schema_migrations')" -eq "$previous_version" ]]
[[ "$(database_scalar "
  SELECT count(*)
  FROM pg_catalog.pg_class
  WHERE oid = to_regclass('public.migration_interruption_probe')")" -eq 0 ]]
[[ "$(database_scalar "
  SELECT count(*)
  FROM users
  WHERE display_name = 'Must Not Exist'")" -eq 0 ]]

docker compose up -d --wait server
curl --fail --silent --show-error \
  "http://127.0.0.1:${PARUTRACKER_HOST_PORT}/readyz" >/dev/null
[[ "$(database_scalar 'SELECT max(version) FROM parutracker_schema_migrations')" -eq "$current_version" ]]
[[ "$(database_scalar "
  SELECT string_agg(id::text, ',' ORDER BY id)
  FROM users
  WHERE display_name IN ('Backup Seed One', 'Backup Seed Two')")" == "$seed_user_ids" ]]
[[ "$(database_scalar "
  SELECT count(*)
  FROM parutracker_schema_migrations
  WHERE version = $current_version
    AND name = '$current_name'")" -eq 1 ]]

printf 'Backup/restore/upgrade verification passed: schema=%s->%s dump_sha256=%s data_sha256=%s\n' \
  "$previous_version" "$current_version" "$dump_sha256" "$after_fingerprint"
