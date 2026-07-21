package migrations

import (
	"bytes"
	"context"
	"crypto/sha256"
	"errors"
	"fmt"
	"io/fs"
	"sort"
	"strconv"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

const advisoryLockID int64 = 0x5061727554726163

type Migration struct {
	Version  int64
	Name     string
	SQL      string
	Checksum [sha256.Size]byte
}

type Runner struct {
	pool       *pgxpool.Pool
	migrations []Migration
	lockWait   time.Duration
}

func New(pool *pgxpool.Pool, source fs.FS, lockWait time.Duration) (*Runner, error) {
	migrations, err := Read(source)
	if err != nil {
		return nil, err
	}
	if len(migrations) == 0 {
		return nil, errors.New("no SQL migrations found")
	}
	return &Runner{pool: pool, migrations: migrations, lockWait: lockWait}, nil
}

func Read(source fs.FS) ([]Migration, error) {
	entries, err := fs.ReadDir(source, ".")
	if err != nil {
		return nil, fmt.Errorf("read migrations directory: %w", err)
	}
	var result []Migration
	versions := make(map[int64]string)
	for _, entry := range entries {
		if entry.IsDir() || !strings.HasSuffix(entry.Name(), ".sql") {
			continue
		}
		versionText, _, ok := strings.Cut(entry.Name(), "_")
		if !ok {
			return nil, fmt.Errorf("migration %q must start with a numeric version and underscore", entry.Name())
		}
		version, err := strconv.ParseInt(versionText, 10, 64)
		if err != nil || version <= 0 {
			return nil, fmt.Errorf("migration %q has an invalid version", entry.Name())
		}
		if existing, ok := versions[version]; ok {
			return nil, fmt.Errorf("migrations %q and %q have duplicate version %d", existing, entry.Name(), version)
		}
		raw, err := fs.ReadFile(source, entry.Name())
		if err != nil {
			return nil, fmt.Errorf("read migration %q: %w", entry.Name(), err)
		}
		upSQL, err := gooseUp(raw)
		if err != nil {
			return nil, fmt.Errorf("parse migration %q: %w", entry.Name(), err)
		}
		versions[version] = entry.Name()
		result = append(result, Migration{
			Version:  version,
			Name:     entry.Name(),
			SQL:      upSQL,
			Checksum: sha256.Sum256([]byte(upSQL)),
		})
	}
	sort.Slice(result, func(i, j int) bool { return result[i].Version < result[j].Version })
	return result, nil
}

func (r *Runner) Run(ctx context.Context) error {
	lockCtx, cancel := context.WithTimeout(ctx, r.lockWait)
	defer cancel()
	conn, err := r.pool.Acquire(lockCtx)
	if err != nil {
		return fmt.Errorf("acquire migration connection: %w", err)
	}
	defer conn.Release()

	if err := acquireLock(lockCtx, conn); err != nil {
		return err
	}
	defer func() {
		unlockCtx, unlockCancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer unlockCancel()
		_, _ = conn.Exec(unlockCtx, "SELECT pg_advisory_unlock($1)", advisoryLockID)
	}()

	if err := ensureTable(ctx, conn); err != nil {
		return err
	}
	applied, err := appliedMigrations(ctx, conn)
	if err != nil {
		return err
	}
	if err := compare(r.migrations, applied, true); err != nil {
		return err
	}
	for _, migration := range r.migrations {
		if _, ok := applied[migration.Version]; ok {
			continue
		}
		if err := apply(ctx, conn, migration); err != nil {
			return err
		}
	}
	return nil
}

func acquireLock(ctx context.Context, conn *pgxpool.Conn) error {
	ticker := time.NewTicker(250 * time.Millisecond)
	defer ticker.Stop()
	for {
		var acquired bool
		if err := conn.QueryRow(ctx, "SELECT pg_try_advisory_lock($1)", advisoryLockID).Scan(&acquired); err != nil {
			return fmt.Errorf("acquire migration advisory lock: %w", err)
		}
		if acquired {
			return nil
		}
		select {
		case <-ctx.Done():
			return fmt.Errorf("acquire migration advisory lock: %w", ctx.Err())
		case <-ticker.C:
		}
	}
}

func (r *Runner) Check(ctx context.Context) error {
	if err := r.pool.Ping(ctx); err != nil {
		return fmt.Errorf("database ping: %w", err)
	}
	conn, err := r.pool.Acquire(ctx)
	if err != nil {
		return fmt.Errorf("acquire migration check connection: %w", err)
	}
	defer conn.Release()
	applied, err := appliedMigrations(ctx, conn)
	if err != nil {
		return err
	}
	return compare(r.migrations, applied, false)
}

type appliedMigration struct {
	name     string
	checksum []byte
}

type queryer interface {
	Query(context.Context, string, ...any) (pgx.Rows, error)
}

func ensureTable(ctx context.Context, conn *pgxpool.Conn) error {
	_, err := conn.Exec(ctx, `
		CREATE TABLE IF NOT EXISTS parutracker_schema_migrations (
			version bigint PRIMARY KEY,
			name text NOT NULL UNIQUE,
			checksum bytea NOT NULL CHECK (octet_length(checksum) = 32),
			applied_at timestamptz NOT NULL DEFAULT now()
		)`)
	if err != nil {
		return fmt.Errorf("create migration ledger: %w", err)
	}
	return nil
}

func appliedMigrations(ctx context.Context, query queryer) (map[int64]appliedMigration, error) {
	rows, err := query.Query(ctx, `
		SELECT version, name, checksum
		FROM parutracker_schema_migrations
		ORDER BY version`)
	if err != nil {
		return nil, fmt.Errorf("read migration ledger: %w", err)
	}
	defer rows.Close()
	result := make(map[int64]appliedMigration)
	for rows.Next() {
		var version int64
		var migration appliedMigration
		if err := rows.Scan(&version, &migration.name, &migration.checksum); err != nil {
			return nil, fmt.Errorf("scan migration ledger: %w", err)
		}
		result[version] = migration
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate migration ledger: %w", err)
	}
	return result, nil
}

func compare(expected []Migration, applied map[int64]appliedMigration, pendingAllowed bool) error {
	known := make(map[int64]Migration, len(expected))
	pendingSeen := false
	for _, migration := range expected {
		known[migration.Version] = migration
		current, ok := applied[migration.Version]
		if !ok {
			pendingSeen = true
			if pendingAllowed {
				continue
			}
			return fmt.Errorf("migration %q is pending", migration.Name)
		}
		if pendingSeen {
			return fmt.Errorf("migration %q is applied after a pending migration", migration.Name)
		}
		if current.name != migration.Name {
			return fmt.Errorf("migration version %d name changed from %q to %q", migration.Version, current.name, migration.Name)
		}
		if !bytes.Equal(current.checksum, migration.Checksum[:]) {
			return fmt.Errorf("migration %q checksum does not match the applied migration", migration.Name)
		}
	}
	for version, current := range applied {
		if _, ok := known[version]; !ok {
			return fmt.Errorf("database has unknown migration %q at version %d", current.name, version)
		}
	}
	return nil
}

func apply(ctx context.Context, conn *pgxpool.Conn, migration Migration) error {
	tx, err := conn.BeginTx(ctx, pgx.TxOptions{})
	if err != nil {
		return fmt.Errorf("begin migration %q: %w", migration.Name, err)
	}
	defer func() {
		rollbackCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = tx.Rollback(rollbackCtx)
	}()
	if _, err := tx.Exec(ctx, migration.SQL); err != nil {
		return fmt.Errorf("apply migration %q: %w", migration.Name, err)
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO parutracker_schema_migrations (version, name, checksum)
		VALUES ($1, $2, $3)`,
		migration.Version, migration.Name, migration.Checksum[:],
	); err != nil {
		return fmt.Errorf("record migration %q: %w", migration.Name, err)
	}
	if err := tx.Commit(ctx); err != nil {
		return fmt.Errorf("commit migration %q: %w", migration.Name, err)
	}
	return nil
}

func gooseUp(raw []byte) (string, error) {
	const upMarker = "-- +goose Up"
	const downMarker = "-- +goose Down"
	text := string(raw)
	up := strings.Index(text, upMarker)
	if up < 0 {
		return "", errors.New("missing -- +goose Up marker")
	}
	text = text[up+len(upMarker):]
	if down := strings.Index(text, downMarker); down >= 0 {
		text = text[:down]
	}
	text = strings.TrimSpace(text)
	if text == "" {
		return "", errors.New("up migration is empty")
	}
	return text + "\n", nil
}
