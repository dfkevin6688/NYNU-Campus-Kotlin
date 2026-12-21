// Package migrations embeds the versioned SQL schema files.
package migrations

import "embed"

// FS holds every *.sql migration in lexical order (0001_..., 0002_...).
//
//go:embed *.sql
var FS embed.FS
