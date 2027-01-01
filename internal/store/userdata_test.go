package store

import (
	"path/filepath"
	"testing"
	"time"
)

func openTestStore(t *testing.T) *Store {
	t.Helper()
	st, err := Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	return st
}

func TestUserProgressIsolatedPerAccount(t *testing.T) {
	st := openTestStore(t)
	now := time.Now()
	if err := st.SetUserProgress("u1", "f1", 1200, 3600, now); err != nil {
		t.Fatal(err)
	}
	if err := st.SetUserProgress("u2", "f1", 60, 3600, now.Add(time.Minute)); err != nil {
		t.Fatal(err)
	}
	s1, ok := st.GetUserMediaState("u1", "f1")
	if !ok || s1.PlayPos != 1200 || s1.Duration != 3600 {
		t.Fatalf("u1 state = %+v ok=%v", s1, ok)
	}
	s2, _ := st.GetUserMediaState("u2", "f1")
	if s2.PlayPos != 60 {
		t.Fatalf("u2 state = %+v", s2)
	}
	// Updating with duration 0 keeps the previously known duration.
	if err := st.SetUserProgress("u1", "f1", 1300, 0, now); err != nil {
		t.Fatal(err)
	}
	s1, _ = st.GetUserMediaState("u1", "f1")
	if s1.PlayPos != 1300 || s1.Duration != 3600 {
		t.Fatalf("after update: %+v", s1)
	}
	all, err := st.GetUserMediaStates("u1")
	if err != nil || len(all) != 1 {
		t.Fatalf("states u1 = %v err=%v", all, err)
	}
}

func TestUserFlagsPartialUpdate(t *testing.T) {
	st := openTestStore(t)
	tr, fa := true, false
	if err := st.SetUserFlag("u1", "f1", &tr, nil); err != nil {
		t.Fatal(err)
	}
	stt, _ := st.GetUserMediaState("u1", "f1")
	if !stt.Favorite || stt.Watchlist {
		t.Fatalf("after favorite: %+v", stt)
	}
	if err := st.SetUserFlag("u1", "f1", nil, &tr); err != nil {
		t.Fatal(err)
	}
	stt, _ = st.GetUserMediaState("u1", "f1")
	if !stt.Favorite || !stt.Watchlist {
		t.Fatalf("favorite must survive watchlist-only update: %+v", stt)
	}
	if err := st.SetUserFlag("u1", "f1", &fa, nil); err != nil {
		t.Fatal(err)
	}
	stt, _ = st.GetUserMediaState("u1", "f1")
	if stt.Favorite || !stt.Watchlist {
		t.Fatalf("clearing favorite: %+v", stt)
	}
}

func TestUserMediaCleanupAndLegacyMigration(t *testing.T) {
	st := openTestStore(t)
	if err := st.UpsertLibrary(LibItem{ID: "f1", Title: "A", MediaType: "movie", PlayPos: 300, Duration: 3600, LastPlayed: time.Now()}); err != nil {
		t.Fatal(err)
	}
	if err := st.MigrateLegacyProgress("admin"); err != nil {
		t.Fatal(err)
	}
	got, ok := st.GetUserMediaState("admin", "f1")
	if !ok || got.PlayPos != 300 {
		t.Fatalf("migrated = %+v ok=%v", got, ok)
	}
	// Second run must not duplicate or overwrite newer positions.
	if err := st.SetUserProgress("admin", "f1", 900, 3600, time.Now()); err != nil {
		t.Fatal(err)
	}
	if err := st.MigrateLegacyProgress("admin"); err != nil {
		t.Fatal(err)
	}
	got, _ = st.GetUserMediaState("admin", "f1")
	if got.PlayPos != 900 {
		t.Fatalf("migration re-ran: %+v", got)
	}
	// Removing the library item drops every state row referencing it.
	if err := st.RemoveItem("f1"); err != nil {
		t.Fatal(err)
	}
	if _, ok := st.GetUserMediaState("admin", "f1"); ok {
		t.Fatal("user_media row survived library removal")
	}
}
