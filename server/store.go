package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	_ "embed"
	"encoding/json"
	"errors"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

//go:embed schema.sql
var schema string

type store struct {
	pool *pgxpool.Pool
}

type problem struct {
	status  int
	Code    string  `json:"code"`
	Current *Change `json:"current,omitempty"`
}

func (p *problem) Error() string { return p.Code }

func (s store) migrate(ctx context.Context, credentials []ledgerCredential) error {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx)
	if _, err := tx.Exec(ctx, "SELECT pg_advisory_xact_lock(74620151)"); err != nil {
		return err
	}
	if _, err := tx.Exec(ctx, schema); err != nil {
		return err
	}
	for _, credential := range credentials {
		if _, err := tx.Exec(ctx, "INSERT INTO yl_ledgers (name) VALUES ($1) ON CONFLICT (name) DO NOTHING", credential.name); err != nil {
			return err
		}
	}
	return tx.Commit(ctx)
}

func (s store) apply(ctx context.Context, scope, ledgerID string, op Operation) (Change, error) {
	encoded, err := json.Marshal(op)
	if err != nil {
		return Change{}, err
	}
	fingerprint := sha256.Sum256(encoded)
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return Change{}, err
	}
	defer tx.Rollback(ctx)

	// Serialize revisions for each authenticated ledger in commit order.
	// A PostgreSQL sequence alone permits visibility out of order.
	var id string
	var head int64
	err = tx.QueryRow(ctx, "SELECT id::text, head FROM yl_ledgers WHERE name = $1 FOR UPDATE", scope).Scan(&id, &head)
	if err != nil {
		return Change{}, err
	}
	if ledgerID != id {
		return Change{}, &problem{status: 409, Code: "ledger_mismatch"}
	}
	if err := op.validate(); err != nil {
		return Change{}, &problem{status: 422, Code: "invalid_record"}
	}

	var stored []byte
	previous := Change{OpID: op.OpID}
	err = tx.QueryRow(ctx, `SELECT fingerprint, revision, record FROM yl_changes
        WHERE ledger_id = $1 AND op_id = $2`, id, op.OpID).
		Scan(&stored, &previous.Revision, &previous.Record)
	if err == nil {
		if !bytes.Equal(fingerprint[:], stored) {
			return Change{}, &problem{status: 409, Code: "operation_reused"}
		}
		return previous, nil
	}
	if !errors.Is(err, pgx.ErrNoRows) {
		return Change{}, err
	}

	current, err := lookup(ctx, tx, id, op.Record.ID)
	if err != nil {
		return Change{}, err
	}
	if (current == nil && op.BaseRevision != 0) || (current != nil && current.Revision != op.BaseRevision) {
		return Change{}, &problem{status: 409, Code: "revision_conflict", Current: current}
	}
	if current != nil && current.Record.Kind != op.Record.Kind {
		return Change{}, &problem{status: 422, Code: "invalid_record"}
	}
	if entry := op.Record.Entry; entry != nil {
		from, err := accountCurrency(ctx, tx, id, entry.AccountID)
		if err != nil {
			return Change{}, err
		}
		if from != entry.Currency {
			return Change{}, &problem{status: 422, Code: "invalid_record"}
		}
		if entry.Type == "transfer" {
			to, err := accountCurrency(ctx, tx, id, entry.ToAccountID)
			if err != nil {
				return Change{}, err
			}
			if to != from {
				return Change{}, &problem{status: 422, Code: "invalid_record"}
			}
		}
	}

	next := Change{Revision: head + 1, OpID: op.OpID, Record: op.Record}
	if _, err := tx.Exec(ctx, `INSERT INTO yl_changes (ledger_id, revision, op_id, fingerprint, record)
        VALUES ($1, $2, $3, $4, $5)`, id, next.Revision, op.OpID, fingerprint[:], op.Record); err != nil {
		return Change{}, err
	}
	if _, err := tx.Exec(ctx, `INSERT INTO yl_records (ledger_id, id, revision) VALUES ($1, $2, $3)
        ON CONFLICT (ledger_id, id) DO UPDATE SET revision = EXCLUDED.revision`, id, op.Record.ID, next.Revision); err != nil {
		return Change{}, err
	}
	if _, err := tx.Exec(ctx, "UPDATE yl_ledgers SET head = $2 WHERE id = $1", id, next.Revision); err != nil {
		return Change{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return Change{}, err
	}
	return next, nil
}

func lookup(ctx context.Context, tx pgx.Tx, ledger, id string) (*Change, error) {
	var current Change
	err := tx.QueryRow(ctx, `SELECT c.revision, c.op_id::text, c.record
        FROM yl_records r JOIN yl_changes c USING (ledger_id, revision)
        WHERE r.ledger_id = $1 AND r.id = $2`, ledger, id).
		Scan(&current.Revision, &current.OpID, &current.Record)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	return &current, err
}

func accountCurrency(ctx context.Context, tx pgx.Tx, ledger, id string) (string, error) {
	if id == cashID || id == bankID {
		return "CNY", nil
	}
	current, err := lookup(ctx, tx, ledger, id)
	if err != nil {
		return "", err
	}
	if current == nil || current.Record.Account == nil {
		return "", &problem{status: 422, Code: "invalid_record"}
	}
	return current.Record.Account.Currency, nil
}

func (s store) page(ctx context.Context, scope, ledgerID string, after int64, limit int) (Page, error) {
	page := Page{Cursor: after, Changes: []Change{}}
	var head int64
	err := s.pool.QueryRow(ctx, "SELECT id::text, head FROM yl_ledgers WHERE name = $1", scope).Scan(&page.LedgerID, &head)
	if err != nil {
		return Page{}, err
	}
	if ledgerID != "" && ledgerID != page.LedgerID {
		return Page{}, &problem{status: 409, Code: "ledger_mismatch"}
	}
	if after > head {
		return Page{}, &problem{status: 409, Code: "cursor_ahead"}
	}
	rows, err := s.pool.Query(ctx, `SELECT revision, op_id::text, record FROM yl_changes
        WHERE ledger_id = $1 AND revision > $2 AND revision <= $3 ORDER BY revision LIMIT $4`,
		page.LedgerID, after, head, limit)
	if err != nil {
		return Page{}, err
	}
	defer rows.Close()
	for rows.Next() {
		var change Change
		if err := rows.Scan(&change.Revision, &change.OpID, &change.Record); err != nil {
			return Page{}, err
		}
		if change.Revision != page.Cursor+1 {
			return Page{}, errors.New("incomplete change log")
		}
		page.Changes = append(page.Changes, change)
		page.Cursor = change.Revision
	}
	if err := rows.Err(); err != nil {
		return Page{}, err
	}
	page.HasMore = page.Cursor < head
	if page.HasMore && len(page.Changes) < limit {
		return Page{}, errors.New("incomplete change log")
	}
	return page, nil
}
