// Package coursereview owns the single atomic transaction for reviewing course feedback.
package coursereview

import (
	"context"
	"database/sql"
	"errors"

	"nynu-campus/server-go/internal/database"
)

type Status string

const (
	StatusApproved Status = "approved"
	StatusRejected Status = "rejected"
	StatusNotFound Status = "not_found"
)

type Result struct {
	Status       Status
	MovedToRules bool
}

// Review moves an approved feedback row into rules and removes it, or only removes it on reject.
// Missing rows are reported through Result (not an error) so callers keep their own response semantics.
func Review(ctx context.Context, db *database.DB, id int64, decision string) (Result, error) {
	if decision != "approve" && decision != "reject" {
		return Result{}, errors.New("invalid decision")
	}
	var result Result
	err := db.Write(ctx, func(ctx context.Context, tx *sql.Tx) error {
		var term, course, method, name string
		err := tx.QueryRowContext(ctx, "SELECT term,course,method,name FROM feedback WHERE id=?", id).
			Scan(&term, &course, &method, &name)
		if errors.Is(err, sql.ErrNoRows) {
			result = Result{Status: StatusNotFound}
			return nil
		}
		if err != nil {
			return err
		}
		moved := false
		if decision == "approve" {
			if _, err := tx.ExecContext(ctx,
				"INSERT OR REPLACE INTO rules(term,course,method,name) VALUES (?,?,?,?)", term, course, method, name); err != nil {
				return err
			}
			moved = true
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM feedback WHERE id=?", id); err != nil {
			return err
		}
		if decision == "approve" {
			result = Result{Status: StatusApproved, MovedToRules: moved}
		} else {
			result = Result{Status: StatusRejected}
		}
		return nil
	})
	if err != nil {
		return Result{}, err
	}
	return result, nil
}
