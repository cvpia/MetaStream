package web

import "embed"

// Files embeds the single-page frontend.
//
//go:embed index.html app.js style.css player-core.js subtitles.js device-shared.js mobile.js tv.js device.css logcenter.js autoplan.js
var Files embed.FS
