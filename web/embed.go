package web

import "embed"

// Files embeds the single-page frontend.
//
//go:embed index.html app.js style.css
var Files embed.FS
