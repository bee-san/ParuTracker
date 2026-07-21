# Upgrades

Upgrade only between versions supported by the release notes. Pin image tags or
digests and never use unattended `latest` updates. Database migrations may make
application rollback unsafe even when an older container still starts.

The canonical Compose implementation is in the repository. Treat this as the
required release procedure; exact image names, migration notes, and supported
upgrade paths come from each tagged release at
<https://github.com/bee-san/ParuTracker/releases>.

## Before upgrading

1. Read every intervening release note for required hops, schema changes,
   configuration renames, Android compatibility, reprocessing, and rollback
   limits.
2. Verify image signature/checksum, provenance, SBOM, architecture, and pinned
   PostGIS compatibility.
3. Export current Compose configuration without publishing secrets.
4. Check `/readyz`, queue health, derivation errors, disk headroom, and the
   current migration version. Resolve existing failures first.
5. Create an encrypted logical backup and complete a clean restore test using
   [Backup and restore](backup-restore.md).
6. Rehearse the upgrade on that restored copy, including the expected data
   volume and migration duration.
7. Announce a maintenance window. Mobile devices safely retain observations in
   their local outboxes while the server is unavailable, subject to device
   storage and Android behavior.

## Upgrade

Set the exact target release in the operator environment, then:

```sh
PARUTRACKER_VERSION=VERSION
PARUTRACKER_IMAGE=ghcr.io/bee-san/parutracker/server:TAG
docker compose pull server db
docker compose up -d --no-build --wait
docker compose ps
curl --fail http://127.0.0.1:8080/healthz
curl --fail http://127.0.0.1:8080/readyz
docker compose logs --tail=200 server
```

The application must acquire a PostgreSQL advisory lock before migrations.
Only one migrator runs. Readiness remains false until the schema is compatible.
Do not scale old and new application versions together unless release notes
explicitly declare mixed-version compatibility.

Use the image digest from the signed release record where the deployment
supports digest references. An exact semantic tag is published for
discoverability, but no moving `latest` tag exists. `--no-build` prevents an
operator checkout from silently replacing the reviewed release image with a
local build.

## Verify

- Running version and image digest match the intended release.
- Migration version is exact and no migration/worker is stuck.
- Aggregate source/derived counts remain plausible.
- A synthetic enrolled device can authenticate, upload once, replay
  idempotently, read bounded history, and receive an authorized live event.
- Sharing pause, device revocation, export authorization, and deletion preview
  still work.
- Queue depth catches up without unbounded memory or derivation errors.
- Logs/metrics contain no coordinates or credentials.
- Android versions allowed by the release compatibility matrix can connect.

Record results and upgrade duration without production location details.

## Interrupted migration

1. Keep the API unavailable and prevent repeated restart loops.
2. Preserve server and PostgreSQL logs in restricted storage.
3. Determine the migration version and transaction state using release-provided
   read-only diagnostics.
4. Do not manually mark a migration complete, edit schema tables, or start an
   older app unless release instructions explicitly require it.
5. If the migration is transactional and documented as retryable, correct the
   cause (for example disk space) and retry the same release once.
6. Otherwise restore the verified pre-upgrade backup into a fresh database,
   verify it, reapply deletion requests after the cutoff, and reopen the old
   release while the upgrade is investigated.

Never restore into or use `--clean` against the partially migrated production
database as an improvised recovery.

`make verify-migrations` runs two concurrent migrators against a slow synthetic
version and proves one ledger row, then injects a failing transactional version
and proves neither its schema object nor ledger row survives before a corrected
retry. `make verify-backup-restore` separately restores the real penultimate
schema and applies the real current migration. These CI drills establish runner
behavior; release notes must still classify each production migration as
transactional/retryable or restore-required.

## Rollback

Container rollback is allowed only when release notes state the database schema
is backward-compatible and no incompatible writes occurred. Otherwise,
rollback means restoring the pre-upgrade backup into a new database. That loses
post-backup server writes unless they can be safely replayed; queued phones may
upload observations again because sample IDs are idempotent.

Keep the failed database isolated until incident review and required evidence
retention are complete, then destroy it securely.

The `parutracker-exports` volume is not part of PostgreSQL rollback. Treat its
files as sensitive and version-independent only when release notes say so.
Cancel/regenerate active exports after database restore if the paired artifact
set was not captured consistently. Never copy an export volume from a newer
release over an older database without an explicit compatibility statement.

## Android rollout

Verify both `gms` and `oss` artifacts, API compatibility, signing identity,
package/version metadata, permissions, disclosure, and staged rollout signals.
Do not force an Android update that removes a person's ability to pause or
export/delete. Server compatibility windows must account for delayed mobile
updates.

## Release limitations

Release notes must call out migration irreversibility, required reprocessing,
downtime, known Android capture gaps, policy status, and a no-safety-guarantee
statement. A successful upgrade does not prove continuous or accurate location.
