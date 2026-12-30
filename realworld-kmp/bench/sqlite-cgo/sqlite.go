// Package sqlite takes the place of modernc.org/sqlite in the measurement: the same driver name, but SQLite in C through cgo.
// scripts/build-bench.sh puts it there with a replace directive, so the program itself stays as it is.
package sqlite

import (
	"database/sql"

	"github.com/mattn/go-sqlite3"
)

func init() { sql.Register("sqlite", &sqlite3.SQLiteDriver{}) }
