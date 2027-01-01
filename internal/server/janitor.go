package server

import (
	"time"
)

// cacheJanitorLoop periodically drops expired in-memory cache entries so a
// long-running NAS process does not grow without bound.
func (s *Server) cacheJanitorLoop() {
	t := time.NewTicker(10 * time.Minute)
	defer t.Stop()
	for range t.C {
		s.pruneCaches()
		s.sieveLibrarySweep()
		s.notifyExpiringAccounts()
	}
}

func (s *Server) pruneCaches() {
	now := time.Now()

	s.downMu.Lock()
	for id, byUA := range s.downs {
		for ua, e := range byUA {
			if e == nil || !now.Before(e.expiresAt) {
				delete(byUA, ua)
			}
		}
		if len(byUA) == 0 {
			delete(s.downs, id)
		}
	}
	s.downMu.Unlock()

	s.probeMu.Lock()
	for k, e := range s.probes {
		if e == nil || now.Sub(e.at) > 24*time.Hour {
			if _, busy := s.probing[k]; !busy {
				delete(s.probes, k)
			}
		}
	}
	s.probeMu.Unlock()

	s.findMu.Lock()
	for k, e := range s.finds {
		if e == nil || now.Sub(e.at) >= findCacheTTL {
			delete(s.finds, k)
		}
	}
	s.findMu.Unlock()

	s.resMu.Lock()
	for id, m := range s.resMeta {
		if m == nil || now.Sub(m.CachedAt) > 2*time.Hour {
			if _, busy := s.accessFlight[id]; !busy {
				delete(s.resMeta, id)
			}
		}
	}
	s.resMu.Unlock()

	s.rawPathMu.Lock()
	for k, e := range s.rawPaths {
		if now.Sub(e.at) > 30*time.Minute {
			delete(s.rawPaths, k)
		}
	}
	s.rawPathMu.Unlock()

	s.subMu.Lock()
	for k, e := range s.subCache {
		if e == nil || now.Sub(e.At) > subCacheTTL {
			delete(s.subCache, k)
		}
	}
	s.subMu.Unlock()

	pruneLoginFails(now)
	s.pruneImageDisk()
}
