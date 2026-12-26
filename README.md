# ParuTracker

[![Discord](https://img.shields.io/discord/754001738184392704?logo=discord&label=Discord)](https://characterdictionary.tokyo/discord)

ParuTracker is a self-hosted, consent-first Android location history and
sharing system. It records observations offline, uploads them
idempotently to a small Go service backed by PostgreSQL/PostGIS, and derives
journeys, activity estimates, visits, recurring places, and a local-time
timeline.

Release publication remains blocked until the versioned physical-device, OEM,
battery, privacy, and policy evidence passes the documented release gate.

Canonical repository: <https://github.com/bee-san/ParuTracker>

## Safety and privacy

ParuTracker handles precise location history. Sharing is intended to be off
until a person explicitly enables it, and every person must be able to pause
recording and sharing without an administrator override. A server operator can
access the host, database, and backups; self-hosting does not remove that trust
relationship.

ParuTracker is not an emergency service, personal safety monitor, crash
detector, or substitute for contacting emergency services. Location can be
late, missing, inaccurate, or unavailable because of device, operating-system,
network, power, or server behavior. Never rely on it to determine whether
someone is safe.

Read [Privacy and consent](docs/privacy-and-consent.md) and the
[threat model](docs/threat-model.md) before operating an instance.

## Architecture

- A native Kotlin/Jetpack Compose Android app captures location through a
  user-started location foreground service.
- Room stores an offline observation outbox; WorkManager uploads acknowledged
  batches when connectivity is available.
- `gms` and `oss` Android flavors keep Google location and activity services
  replaceable.
- A Go API authenticates each device, enforces circle sharing boundaries, and
  sends live updates only to foreground viewers.
- PostgreSQL/PostGIS stores immutable raw observations and reproducible,
  versioned derived data. PostgreSQL also backs asynchronous jobs.
- Tailscale is a supported network path, not an embedded dependency.

See [Architecture](docs/architecture.md), [data model](docs/data-model.md), and
[algorithms](docs/algorithms.md).

## Deployment

On a clean checkout, one non-interactive command creates a mode-`0600` `.env`
with independent random secrets, builds the application, starts PostGIS, runs
migrations, and waits for readiness:

```sh
make compose-up
```

Review `PARUTRACKER_PUBLIC_URL` before enrolling a phone. The server binds to
loopback by default; PostGIS has no host-published port. The application runs
as UID/GID 10001 with a read-only root filesystem. Database data and generated
export artifacts use separate named volumes; both contain sensitive location
data.

Put the service behind HTTPS, Tailscale Serve, or another deliberately
configured ingress. Pin a release tag or digest and never track a moving
`latest` tag. See [Deployment](docs/deployment.md).

## Operations and release gates

`make e2e` proves a clean Compose deployment, authorization, background
derivation/export/deletion workers, WebSocket sharing pause, export checksums,
scoped rebuild, non-root/read-only constraints, and graceful restart.
`make operations` runs isolated destructive migration and
backup-destroy-restore-upgrade drills. Each script uses a unique Compose project
and removes its containers, networks, volumes, and sensitive scratch data.

CI separately verifies OpenAPI, Go tests, both Android flavors in debug and
release-candidate modes, APK checksums, `linux/amd64` and `linux/arm64`
application images, SBOM/provenance, vulnerabilities, secrets, and dependency
licenses.

Release publication accepts exact semantic tags only, never publishes a moving
`latest`, and fails unless
`docs/release-validation/<version>.md` records completed physical-device,
OEM, 24-hour battery, privacy, and policy evidence with all required sign-offs.
Emulator or CI results cannot satisfy that gate.

## Documentation

- [Android background location and Play disclosures](docs/android-background-location.md)
- [Android privacy and Play disclosure worksheet](docs/android-privacy-and-play-disclosures.md)
- [Backup and restore](docs/backup-restore.md)
- [Upgrades](docs/upgrades.md)
- [Release validation template](docs/release-validation/TEMPLATE.md)
- [Release notes template](docs/release-notes-template.md)
- [Security policy](SECURITY.md)
- [Clean-room provenance](docs/provenance.md)
- [Architecture decisions](docs/adr/)

## Contributing and license

Read [CONTRIBUTING.md](CONTRIBUTING.md) before submitting work. In particular,
contributors must document provenance and must not copy source from
unlicensed or incompatible projects.

ParuTracker is licensed under the GNU Affero General Public License,
version 3 or any later version (`AGPL-3.0-or-later`). See [LICENSE](LICENSE).
Corresponding source is published at
<https://github.com/bee-san/ParuTracker>.
