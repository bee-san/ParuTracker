# Deployment

This is the deployment contract for ParuTracker releases. The canonical
`compose.yaml` builds or runs the `server`, starts the private `db`, and offers
an optional `reverse-proxy` profile. Do not treat an untagged development
snapshot as production-ready.

Obtain release files only from
<https://github.com/bee-san/ParuTracker/releases>.

## Topology

The default Compose project contains:

- `server`: non-root Go API, WebSocket, migration runner, and
  PostgreSQL-backed workers; and
- `db`: pinned PostgreSQL/PostGIS with a named data volume and no host-published
  port.

The application image supports `linux/amd64` and `linux/arm64`. The exact
`postgis/postgis:17-3.5` index pinned by the initial Compose release currently
publishes an upstream `linux/amd64` image only. Therefore the bundled
one-command stack is verified on amd64; arm64 operators need a
release-approved, digest-pinned PostgreSQL 17/PostGIS 3.5 image and a completed
restore/upgrade rehearsal. Do not silently substitute an unreviewed database
image.

The server may publish `127.0.0.1:8080` for Tailscale Serve or a local reverse
proxy. To expose it on a LAN/Internet interface, terminate HTTPS and apply
access controls deliberately. Never expose PostgreSQL.

The app root filesystem is read-only and the process is explicitly UID/GID
10001. The only persistent writable app path is
`/var/lib/parutracker/exports`, backed by `parutracker-exports`. Docker
initializes a fresh volume from an image directory owned by 10001. Do not
replace it with a bind mount unless that path is mode-restricted and writable
by 10001.

## Host prerequisites

- A supported Linux host with current Docker Engine and Compose v2.
- Persistent storage sized for observations, indexes, jobs, exports, and
  backup staging.
- Working UTC clock synchronization.
- An HTTPS hostname, encrypted tailnet path, or equivalent private ingress.
- A separate encrypted backup destination.

Use a dedicated unprivileged operator account. Restrict Docker access: control
of the Docker socket is effectively root and grants access to location data and
secrets.

## Release files and secrets

Use files from one tagged release. Pin a semantic image tag or digest; never
automatically track `latest`. Verify published checksums, signatures,
provenance, and SBOM before starting.

The expected configuration namespace is `PARUTRACKER_`:

<!-- markdownlint-disable MD013 -->

| Setting | Purpose |
| --- | --- |
| `PARUTRACKER_DATABASE_URL` | Internal PostgreSQL connection; keep credentials out of logs |
| `PARUTRACKER_PUBLIC_URL` | Exact external HTTPS or tailnet URL shown to clients |
| `PARUTRACKER_LISTEN_ADDR` | Container listener, normally `:8080` |
| `PARUTRACKER_BOOTSTRAP_ADMIN_SECRET` or `_FILE` | Generated bootstrap secret; direct value is used by the current Compose file and file input is preferred where an external secret mount is configured |
| `PARUTRACKER_LOG_LEVEL` | Structured-log level |
| `PARUTRACKER_EXPORT_DIR` | Fixed by Compose to `/var/lib/parutracker/exports`; generated files are sensitive and ephemeral |
| Optional map-style settings | MapLibre style/provider selected by operator |
| `PARUTRACKER_GEOCODER_PROVIDER` | `photon` (default) or `nominatim`; ignored while geocoding is disabled |
| Optional geocoder settings | Provider URL, required user agent, attribution, and global request rate |
| Optional retention/metrics settings | Explicit local policy |

<!-- markdownlint-enable MD013 -->

Generate secret material with a cryptographically secure tool. The current
Compose file reads direct values from a local `.env`; restrict that file to the
operator and never commit or share it. An external deployment may instead mount
a read-only secret and use `PARUTRACKER_BOOTSTRAP_ADMIN_SECRET_FILE`. Refuse
example/default secrets. Do not place secrets in Compose command lines, labels,
committed files, or support output.

## Initial start

After reading release notes, a clean checkout can initialize and start with:

```sh
make compose-up
```

This invokes `tools/deploy-compose.sh`. If `.env` is absent, it uses `openssl`
to create independent 256-bit bootstrap and database secrets, writes `.env`
with mode `0600`, validates Compose, builds, starts, and waits. It never
overwrites an existing `.env`. Review and replace the default loopback
`PARUTRACKER_PUBLIC_URL` before phone enrollment.

The equivalent explicit setup is:

```sh
umask 077
cp .env.example .env
sed -i "s|replace-with-a-random-secret|$(openssl rand -hex 32)|" .env
sed -i "s|replace-with-a-different-random-secret|$(openssl rand -hex 32)|" .env
chmod 600 .env
```

Review `.env` manually. Do not use its default `http://localhost:8080` from a
phone. Then validate and start:

```sh
docker compose config
docker compose build --pull server
docker compose up -d --wait
docker compose ps
curl --fail http://127.0.0.1:8080/healthz
curl --fail http://127.0.0.1:8080/readyz
```

`/healthz` proves the process is responsive. `/readyz` additionally requires
database connectivity and compatible migrations. Do not send clients to an
instance that is live but not ready.

Inspect startup logs for migration completion without sharing logs publicly:

```sh
docker compose logs --tail=200 server
```

The migration runner must hold a PostgreSQL advisory lock so concurrent
containers cannot migrate together. The server should use a read-only root
filesystem and writable named/tmpfs mounts only where required.

The release Dockerfile pins its Go and Alpine image indexes and package
versions. Compose pins PostGIS and optional Caddy by index digest. A release
workflow publishes only the exact semantic application tag plus digest; there
is no `latest` tag. Verify the published digest and attestations because a tag
alone is not immutable.

Create a short-lived, one-use enrollment code:

```sh
docker compose exec -T server /app/parutracker admin enrollment create \
  --display-name "Example User" --timezone UTC --ttl 15m
```

The JSON output contains `code`, `server_url`, and a versioned
`enrollment_uri`. Enter the code manually or render `enrollment_uri` as a QR
code locally and scan it in the Android app. The URI embeds the short-lived
credential and server address; do not put either value into shell history,
chat archives, logs, screenshots, or issue reports.

## Tailscale Serve

Install and authenticate Tailscale on the host, not in the ParuTracker
container. Publish only the loopback-bound server:

```sh
tailscale serve --bg 8080
tailscale serve status
```

Use the HTTPS MagicDNS URL reported by `tailscale serve status` as
`PARUTRACKER_PUBLIC_URL`. Tailscale CLI syntax and policy evolve; verify the
current [Tailscale Serve documentation](https://tailscale.com/kb/1242/tailscale-serve)
for the installed version.

Do not give the application container a tailnet auth key or Docker socket.
Tailnet ACLs/grants should restrict who can reach the service. ParuTracker
device authentication and circle authorization remain required because a
tailnet member or enrolled device may be compromised.

## Reverse proxy

An existing proxy may forward HTTPS/WebSocket traffic to
`http://127.0.0.1:8080`. Configure:

- valid certificates and redirect from HTTP to HTTPS;
- WebSocket upgrade and conservative idle timeouts;
- request body/time limits compatible with bounded upload batches;
- trusted proxy headers only from the proxy itself;
- log redaction for query strings, authorization, invitation/enrollment codes,
  coordinates, and export URLs; and
- no proxy cache for authenticated location or export responses.

The bundled Caddy profile uses `PARUTRACKER_HOSTNAME`:

```sh
PARUTRACKER_HOSTNAME=tracker.example.net \
  docker compose --profile reverse-proxy up -d --build --wait
```

If plain HTTP over an encrypted tailnet is supported by an Android build, it
must require an explicit narrowly scoped insecure-HTTP choice and show a
persistent warning. Ordinary LAN HTTP is not a safe default.

## Map and reverse geocoding

ParuTracker does not bundle global tiles or geocoder data. Configure a MapLibre
style whose provider permits the expected use and display required attribution.
Reverse geocoding is off until `PARUTRACKER_GEOCODER_URL` is set; manual naming
remains available. Set `PARUTRACKER_GEOCODER_PROVIDER=photon` (the default) or
`nominatim` to match that endpoint. Configure the provider-required user agent,
global rate limit, cache, acceptable-use policy, and attribution. Do not send
every raw sample to a geocoder.

## Operations

Check readiness, database disk capacity, queue depth/age, derivation errors,
request status/latency, backup age, and both named-volume capacities. Metrics
must contain aggregate counts and latency, not user IDs, coordinates, tokens,
or place names. Delegate structured-log rotation to Docker and apply short,
explicit retention.

Generated exports contain precise history and are mode `0600` under
`parutracker-exports`. The worker expires artifacts after their bounded TTL and
API cancellation removes them. Monitor cleanup, do not expose the volume, and
securely destroy it when decommissioning. A PostgreSQL logical dump does not
contain this filesystem volume.

Graceful restarts must drain bounded HTTP/WebSocket work and leave durable jobs
for restart:

```sh
docker compose restart --timeout 30 server
docker compose up -d --wait server
curl --fail http://127.0.0.1:8080/readyz
```

`tools/verify-compose.sh` proves SIGTERM shutdown, a new process start,
readiness, and unchanged seeded row counts. It also checks UID/GID 10001,
read-only root, the writable export mount, dropped capabilities, unpublished
PostgreSQL, migration count, and credential-free logs.

Revoke a lost device or leaked invitation immediately. Treat host, database,
export volume, backup, or operator-account access as a sensitive location-data
incident.

## Data control

Exports are owner-authorized, expire, and need protected download paths.
Range/location/account deletion rebuilds affected derived data. Backups are not
rewritten, so publish backup retention and reapply post-backup deletions after a
restore before reopening access.

## Validation and limitations

Before production use, complete [backup/restore](backup-restore.md), perform an
upgrade rehearsal, review [privacy and consent](privacy-and-consent.md), and
record physical Android evidence using the
[release-validation template](release-validation/TEMPLATE.md).

Automated release gates additionally require server/Android/OpenAPI/e2e tests,
both application image architectures, checksummed GMS/OSS debug and release
candidates, signed release APKs, SBOM/provenance, vulnerability, secret, and
license checks, privacy/Play records, and the completed physical-device
evidence file. CI and emulators cannot establish OEM lifecycle or battery
behavior and cannot replace that evidence.

ParuTracker is not an emergency service or personal safety monitor. Server
health does not imply that a phone is reporting, a marker is current, or a
location is accurate.
