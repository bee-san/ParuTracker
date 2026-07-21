# Backup and restore

Backups contain highly sensitive location history, identities, consent state,
device-token hashes, invitations, audit events, and possibly export metadata.
Restrict and encrypt them separately from the live host. A successful backup
command is not proof of recoverability; only a clean restore and verification
is.

ParuTracker ships `parutracker admin backup` and `admin restore`. They invoke
the pinned PostgreSQL client tools, produce/verify a checksum manifest, and
refuse restore unless the operator confirms a fresh database. In Compose, the
`server` root filesystem is read-only; `/tmp` is ephemeral and the export
volume is persistent. Stage operator backups in `/tmp` so they are not retained
as user exports, then copy both generated files to protected host storage
immediately.

Compose also mounts `parutracker-exports` at
`/var/lib/parutracker/exports` for generated user exports. Those files are
separate from PostgreSQL and are not included in `pg_dump`. They contain
precise location data and require the same encryption, access, retention, and
secure-destruction controls as a database dump.

## Policy

Define and publish:

- backup frequency and recovery point objective;
- restore time objective;
- encrypted storage locations and access owners;
- retention and deletion schedule;
- off-host/off-site copy policy;
- key recovery and rotation;
- restore-test frequency; and
- how user deletions are reapplied after restore.

Use at least one copy outside the Docker host. Never commit a dump, manifest,
encryption key, or real location fixture.

## Backup set

A backup set contains:

1. a custom-format `pg_dump` from the release's database;
2. the generated `.manifest.json` with format, UTC creation time, ParuTracker
   version, and dump SHA-256;
3. an operator record adding image digest, PostgreSQL/PostGIS versions, schema
   migration version, dump filename/size, and anonymized row-count checks;
4. encrypted operator configuration needed to rebuild the instance, excluding
   replaceable runtime logs; and
5. an append-only record of deletion requests newer than the backup, stored
   securely and without raw coordinates.

Do not back up the live PostgreSQL volume with an ordinary filesystem copy.
Crash-consistent volume snapshots require database-aware storage procedures and
must still be restore-tested.

Generated export artifacts normally should expire and be regenerated instead
of being retained in backups. If policy requires preserving active downloads,
stop the app and capture `parutracker-exports` consistently with the database,
encrypted and mode-restricted, preserving UID/GID 10001 and file mode `0600`.
Without that paired volume, restored active export metadata can refer to an
unavailable artifact; cancel the affected export through the API and request a
new one. Never restore stale exports into a publicly reachable instance.

## Create a logical backup

Choose a restricted directory and prevent other local users from reading it:

```sh
umask 077
mkdir -p backups
stamp="$(date -u +%Y%m%dT%H%M%SZ)"
dump="parutracker-${stamp}.dump"
docker compose exec -T server /app/parutracker admin backup \
  --output "/tmp/${dump}"
docker compose cp "server:/tmp/${dump}" "backups/${dump}"
docker compose cp "server:/tmp/${dump}.manifest.json" \
  "backups/${dump}.manifest.json"
sha256sum "backups/parutracker-${stamp}.dump" \
  > "backups/parutracker-${stamp}.dump.sha256"
docker compose exec -T server rm -f \
  "/tmp/${dump}" "/tmp/${dump}.manifest.json"
```

Compare the independent checksum with the generated manifest, then add the
operator record. Do not put connection passwords, bearer tokens,
enrollment/invitation codes, coordinates, place names, or identifiable
per-user rows in it. Encrypt the complete set with an approved operator tool,
copy it off-host, verify the remote checksum, and remove unencrypted staging
copies according to policy.

The generated manifest is deliberately strict and contains
`postgresql-custom-v1`, UTC creation time, application version, and dump
SHA-256. Keep database/PostGIS versions, schema version, image digest, aggregate
counts, and anonymized data fingerprints in a separate signed operator record;
adding fields to the generated manifest makes restore reject it.

## Restore drill

Restore into an isolated, empty database on a test host. Do not overwrite the
only production database and do not expose the restored API to users.

1. Verify signatures/checksums and decrypt into a restricted temporary path.
2. Install the exact ParuTracker and PostGIS versions recorded in the manifest.
3. Start a fresh empty database with no external port.
4. Stop the application/workers so they cannot migrate or write during restore.
5. Create a clean target database from PostgreSQL `template0`. The database
   server must have the matching PostGIS package available, but do not
   pre-create PostGIS extensions or extension-owned schemas in the target; the
   archive contains their declarations.
6. Restore with single-owner/no-ACL semantics appropriate to the release.
7. Start the recorded application version and wait for readiness.
8. Compare migration version, aggregate row counts, referential checks, and
   anonymized checksums from the manifest.
9. Exercise authentication, bounded history reads, derived-data integrity, and
   a synthetic export.
10. Reapply every deletion after the backup cutoff, verify associated derived
    rebuilds, then run the current upgrade procedure if this is disaster
    recovery.

The Compose PostGIS image initializes the configured database with PostGIS for
normal first boot. Before restoring, recreate that database from `template0`;
restoring over the initialized target would collide with extension-owned
schemas such as `tiger` and `topology`. A fresh restore target has no tables,
extensions, schemas beyond PostgreSQL defaults, or migration ledger.

For the Compose database used in an isolated restore drill:

```sh
docker compose exec -T db dropdb --username parutracker \
  --maintenance-db postgres --force parutracker
docker compose exec -T db createdb --username parutracker \
  --maintenance-db postgres --owner parutracker \
  --template template0 parutracker
```

For a native binary with access to the dump and a fresh configured database,
the checked restore command is:

```sh
parutracker admin restore \
  --input backups/parutracker-YYYYMMDDTHHMMSSZ.dump \
  --confirm-fresh-database
```

The dump's `.manifest.json` must be alongside it. For Compose, use a
release-provided temporary read-only bind mount or copy the dump and manifest
into an isolated server container that targets the new database; do not place
them in the live service. The target database must be empty. `--clean` is
intentionally omitted to avoid accidental destructive use. Follow the tagged
release's documented database creation and PostGIS extension steps.

## Verification record

Record date, operator, source and target release, image digest, database and
PostGIS versions, backup/checksum identifiers, duration, aggregate comparisons,
deletions replayed, synthetic functional checks, and any warnings. Exclude
coordinates, names, credentials, and screenshots of real history.

Destroy the isolated restored environment and plaintext staging data after the
test. Verify destruction under the storage provider's model.

## Automated destructive drill

Run:

```sh
make verify-backup-restore
```

`tools/verify-backup-restore.sh` creates a unique Compose project, applies the
real penultimate migration set, seeds synthetic records, captures every public
table's row count and deterministic SHA-256, creates a custom archive and
strict manifest, validates `pg_restore --list`, destroys all project volumes,
starts a fresh PostGIS database, proves a tampered archive is rejected, restores
the valid archive, and compares every count/checksum byte-for-byte. It then
proves a deliberately failed migration leaves no table or ledger row before
starting the candidate and applying the real current migration. A trap removes
containers, networks, volumes, and restricted scratch files on success or
failure.

This drill is synthetic proof of the software path, not a substitute for an
operator restore rehearsal against the release's encrypted backup system.

## Failure and recovery

- A checksum/signature mismatch blocks restore.
- An incomplete dump is discarded and replaced; do not silently accept it.
- A restore error leaves the target isolated for investigation, then it is
  rebuilt from a fresh empty database.
- A migration failure after restore follows [Upgrades](upgrades.md); do not
  improvise a downgrade against a partially migrated schema.
- If deletion replay records are unavailable, do not reopen the restored
  service until privacy impact and required remediation are resolved.
- If paired export artifacts are unavailable, do not claim active download
  links were recovered; cancel/regenerate them and record the gap.

## Deletion limitation

Deleting live data does not alter retained backups. Backups remain inaccessible
except for controlled restore, expire on the published schedule, and require
post-restore deletion replay. Tell users this before confirming deletion.

Backups improve availability but cannot make ParuTracker a safety or emergency
service.
