// Package web embeds the admin templates and static assets.
package web

import "embed"

// FS holds templates/admin/*.html and static/admin/*.
//
//go:embed templates/admin/*.html static/admin/*
var FS embed.FS
