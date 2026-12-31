// Package sqlite takes the place of modernc.org/sqlite in the measurement: the same driver name, but SQLite in C through cgo.
// scripts/build-bench.sh puts it there with a replace directive, so the program itself stays as it is.
package sqlite

import (
	"context"
	"database/sql"
	"database/sql/driver"

	"github.com/mattn/go-sqlite3"
)

func init() { sql.Register("sqlite", &sqliteDriver{}) }

type sqliteDriver struct{ sqlite3.SQLiteDriver }

func (d *sqliteDriver) Open(name string) (driver.Conn, error) {
	c, err := d.SQLiteDriver.Open(name)
	if err != nil {
		return nil, err
	}
	return &conn{c.(*sqlite3.SQLiteConn)}, nil
}

// conn begins a read-only transaction with a plain BEGIN, as modernc.org/sqlite does; go-sqlite3 uses _txlock for every transaction.
type conn struct{ *sqlite3.SQLiteConn }

func (c *conn) BeginTx(ctx context.Context, opts driver.TxOptions) (driver.Tx, error) {
	if !opts.ReadOnly {
		return c.SQLiteConn.BeginTx(ctx, opts)
	}
	if _, err := c.ExecContext(ctx, "BEGIN", nil); err != nil {
		return nil, err
	}
	return readTx{c.SQLiteConn}, nil
}

type readTx struct{ c *sqlite3.SQLiteConn }

func (t readTx) Commit() error   { return t.end("COMMIT") }
func (t readTx) Rollback() error { return t.end("ROLLBACK") }

func (t readTx) end(sql string) error {
	_, err := t.c.ExecContext(context.Background(), sql, nil)
	return err
}
