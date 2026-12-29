package server

import (
	"encoding/json"
	"log"
	"math"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"meta/internal/media"
	"meta/internal/store"
)

// probeDiskMu serializes persistence of probes.json so concurrent storeProbe
// calls cannot write an older snapshot over a newer one.
var probeDiskMu sync.Mutex

// ---------- persisted probe cache ----------

type probeRecord struct {
	PickCode string           `json:"pickCode"`
	At       time.Time        `json:"at"`
	Mode     string           `json:"mode"`
	Reason   string           `json:"reason"`
	Probe    *media.ProbeInfo `json:"probe"`
}

func (s *Server) probeCacheFile() string {
	cfg := s.st.Snapshot().Config
	dir := strings.TrimSpace(cfg.Play.CacheDir)
	if dir == "" {
		dir = "./data/cache"
	}
	return filepath.Join(dir, "probes.json")
}

func (s *Server) loadProbeCache() {
	b, err := os.ReadFile(s.probeCacheFile())
	if err != nil {
		return
	}
	var disk struct {
		Probes map[string]probeRecord `json:"probes"`
	}
	if json.Unmarshal(b, &disk) != nil || len(disk.Probes) == 0 {
		return
	}
	s.probeMu.Lock()
	for id, r := range disk.Probes {
		if r.Probe == nil {
			continue
		}
		s.probes[id] = &probeEntry{probe: r.Probe, at: r.At, mode: r.Mode, reason: r.Reason, itemKey: r.PickCode}
	}
	s.probeMu.Unlock()
	// Backfill missing durations in the persisted library from the probe cache.
	snap := s.st.Snapshot()
	for i := range snap.Library {
		it := snap.Library[i]
		if it.Duration > 0 {
			continue
		}
		if e := s.cachedProbe(&it); e != nil && e.probe.Duration > 0 {
			d := e.probe.Duration
			_ = s.st.UpdateItem(it.ID, func(dst *store.LibItem) {
				if dst.Duration <= 0 {
					dst.Duration = d
				}
			})
		}
	}
}

func (s *Server) storeProbe(id string, e *probeEntry) {
	probeDiskMu.Lock()
	defer probeDiskMu.Unlock()
	s.probeMu.Lock()
	s.probes[id] = e
	disk := struct {
		Probes map[string]probeRecord `json:"probes"`
	}{Probes: map[string]probeRecord{}}
	for k, v := range s.probes {
		if v == nil || v.probe == nil {
			continue
		}
		disk.Probes[k] = probeRecord{PickCode: v.itemKey, At: v.at, Mode: v.mode, Reason: v.reason, Probe: v.probe}
	}
	s.probeMu.Unlock()
	// Persist the real runtime so the progress bar has a duration even when
	// the item was imported before it could be probed.
	if e != nil && e.probe != nil && e.probe.Duration > 0 {
		if err := s.st.UpdateItem(id, func(dst *store.LibItem) {
			if math.Abs(dst.Duration-e.probe.Duration) > 1 {
				dst.Duration = e.probe.Duration
			}
		}); err != nil {
			log.Printf("persist duration %s failed: %v", id, err)
		}
	}
	b, err := json.MarshalIndent(disk, "", "  ")
	if err != nil {
		return
	}
	path := s.probeCacheFile()
	if os.MkdirAll(filepath.Dir(path), 0o755) != nil {
		return
	}
	tmp := path + ".tmp"
	if os.WriteFile(tmp, b, 0o644) == nil {
		_ = os.Rename(tmp, path)
	}
}
