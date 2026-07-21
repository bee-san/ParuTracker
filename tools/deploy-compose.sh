#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

if [[ ! -f .env ]]; then
  command -v openssl >/dev/null 2>&1 || {
    printf 'openssl is required to generate .env secrets\n' >&2
    exit 1
  }

  umask 077
  temporary_env="$(mktemp "$repo_root/.env.XXXXXX")"
  trap 'rm -f "$temporary_env"' EXIT
  admin_secret="$(openssl rand -hex 32)"
  database_password="$(openssl rand -hex 32)"
  awk \
    -v admin_secret="$admin_secret" \
    -v database_password="$database_password" \
    '{
      gsub("replace-with-a-random-secret", admin_secret)
      gsub("replace-with-a-different-random-secret", database_password)
      print
    }' .env.example >"$temporary_env"
  chmod 0600 "$temporary_env"
  mv "$temporary_env" .env
  trap - EXIT
  printf 'Created restricted .env with generated secrets; review PARUTRACKER_PUBLIC_URL before phone enrollment.\n'
fi

docker compose config --quiet
docker compose up -d --build --wait
docker compose ps
