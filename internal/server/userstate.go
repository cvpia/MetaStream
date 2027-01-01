package server

import (
	"net/http"
	"sort"
	"time"

	"meta/internal/store"
)

// systemUserKey is the bucket used for internal (STRM / ?key=) consumers that
// have no account; they never write progress, so the bucket stays empty.
const systemUserKey = "__system__"

// userKey returns the account that owns personal state (progress, favorites)
// for this request.
func (s *Server) userKey(r *http.Request) string {
	if id := s.currentIdentity(r); id != nil && id.User != nil && id.User.ID != "" {
		return id.User.ID
	}
	return systemUserKey
}

type userCardsEntry struct {
	rev     uint64
	progRev uint64
	cards   []libCard
}

// bumpUserProgress invalidates cached per-user cards after a write.
func (s *Server) bumpUserProgress(userID string) {
	s.libCardsMu.Lock()
	if s.userProgRev == nil {
		s.userProgRev = map[string]uint64{}
	}
	s.userProgRev[userID]++
	s.libCardsMu.Unlock()
}

// libraryCardsFor builds (and caches) the library cards as seen by one user:
// playback positions, watched counts and favorites are overlaid from that
// account's own rows in user_media instead of the shared LibItem fields.
func (s *Server) libraryCardsFor(userID string) []libCard {
	if userID == "" {
		userID = systemUserKey
	}
	rev := s.st.Revision()
	s.libCardsMu.Lock()
	entry, ok := s.userCards[userID]
	progRev := s.userProgRev[userID]
	s.libCardsMu.Unlock()
	if ok && entry.rev == rev && entry.progRev == progRev {
		return entry.cards
	}
	states, _ := s.st.GetUserMediaStates(userID)
	cards := buildLibraryCards(overlayUserStates(s.st.LibraryShallow(), states))
	markFavorites(cards, states)
	s.libCardsMu.Lock()
	if s.userCards == nil {
		s.userCards = map[string]userCardsEntry{}
	}
	if len(s.userCards) > 32 {
		// bound memory when many accounts cycle through; entries rebuild lazily
		s.userCards = map[string]userCardsEntry{}
	}
	s.userCards[userID] = userCardsEntry{rev: rev, progRev: progRev, cards: cards}
	s.libCardsMu.Unlock()
	return cards
}

// overlayUserStates copies lib and replaces each item's playback fields with
// the given user's state. Items the user never played show no progress.
func overlayUserStates(lib []store.LibItem, states map[string]store.UserMediaState) []store.LibItem {
	out := make([]store.LibItem, len(lib))
	copy(out, lib)
	for i := range out {
		out[i].PlayPos = 0
		out[i].LastPlayed = time.Time{}
		st, ok := states[out[i].ID]
		if !ok {
			continue
		}
		out[i].PlayPos = st.PlayPos
		out[i].LastPlayed = st.LastPlayed
		if st.Duration > 0 {
			out[i].Duration = st.Duration
		}
	}
	return out
}

func markFavorites(cards []libCard, states map[string]store.UserMediaState) {
	if len(states) == 0 {
		return
	}
	for i := range cards {
		c := &cards[i]
		fav := false
		if c.EpisodeCount > 0 {
			for _, id := range c.EpisodeIDs {
				if states[id].Favorite {
					fav = true
					break
				}
			}
		} else if len(c.VersionIDs) > 0 {
			for _, id := range c.VersionIDs {
				if states[id].Favorite {
					fav = true
					break
				}
			}
		} else if states[c.ID].Favorite {
			fav = true
		}
		c.Favorite = fav
	}
}

// applyUserState overlays one user's progress onto an item fetched from the
// shared library snapshot (used by playback / info endpoints).
func (s *Server) applyUserState(item *store.LibItem, userID string) {
	if item == nil {
		return
	}
	if userID == "" || userID == systemUserKey {
		return
	}
	st, ok := s.st.GetUserMediaState(userID, item.ID)
	if !ok {
		item.PlayPos = 0
		item.LastPlayed = time.Time{}
		return
	}
	item.PlayPos = st.PlayPos
	item.LastPlayed = st.LastPlayed
	if st.Duration > 0 {
		item.Duration = st.Duration
	}
}

// statesForEpisodes returns the user's states keyed by library id, used when
// rendering the episode list of a TV show.
func (s *Server) statesForUser(userID string) map[string]store.UserMediaState {
	if userID == "" || userID == systemUserKey {
		return nil
	}
	m, err := s.st.GetUserMediaStates(userID)
	if err != nil {
		return nil
	}
	return m
}

// handleFavorite toggles the personal favorite (or watchlist) flag of a
// library item for the current account.
func (s *Server) handleFavorite(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if _, ok := s.st.GetLibItem(id); !ok {
		writeErr(w, 404, "影视库中不存在该条目")
		return
	}
	var in struct {
		Favorite  *bool `json:"favorite"`
		Watchlist *bool `json:"watchlist"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	if in.Favorite == nil && in.Watchlist == nil {
		writeErr(w, 400, "缺少 favorite 或 watchlist")
		return
	}
	userID := s.userKey(r)
	if userID == systemUserKey {
		writeErr(w, 400, "当前会话不支持个人收藏")
		return
	}
	if err := s.st.SetUserFlag(userID, id, in.Favorite, in.Watchlist); err != nil {
		writeErr(w, 500, "保存收藏失败："+err.Error())
		return
	}
	s.bumpUserProgress(userID)
	cur, _ := s.st.GetUserMediaState(userID, id)
	writeJSON(w, 200, map[string]any{"ok": true, "favorite": cur.Favorite, "watchlist": cur.Watchlist})
}

// handleContinue returns the current user's "continue watching" list: cards
// with partial progress (1%–95%), most recently played first.
func (s *Server) handleContinue(w http.ResponseWriter, r *http.Request) {
	userID := s.userKey(r)
	cards := s.libraryCardsFor(userID)
	out := make([]libCard, 0, 20)
	for _, c := range cards {
		p := itemPct(store.LibItem{Duration: c.Duration, PlayPos: c.PlayPos})
		if p < 0.01 || p >= 0.95 || c.LastPlayed.IsZero() {
			continue
		}
		out = append(out, c)
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].LastPlayed.After(out[j].LastPlayed) })
	if len(out) > 24 {
		out = out[:24]
	}
	writeJSON(w, 200, map[string]any{"items": out})
}

// migrateLegacyProgress seeds per-user rows from the old shared progress once
// so the first account keeps its resume points after upgrading.
func (s *Server) migrateLegacyProgress() {
	if adm, err := s.st.GetAdminUser(); err == nil && adm != nil && adm.ID != "" {
		if err := s.st.MigrateLegacyProgress(adm.ID); err != nil {
			s.log().Warn("library", "旧播放进度迁移跳过", map[string]any{"error": err.Error()})
		}
	}
}

// applyStateToVersions overlays the user's progress onto movie version entries.
func applyStateToVersions(vers []libVersion, states map[string]store.UserMediaState) {
	if len(states) == 0 {
		return
	}
	for i := range vers {
		st, ok := states[vers[i].ID]
		if !ok {
			vers[i].PlayPos = 0
			vers[i].LastPlayed = time.Time{}
			continue
		}
		vers[i].PlayPos = st.PlayPos
		vers[i].LastPlayed = st.LastPlayed
		if st.Duration > 0 {
			vers[i].Duration = st.Duration
		}
	}
}
