package server

import (
	"context"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"meta/internal/store"
)

func TestLibraryCardsPerUserOverlay(t *testing.T) {
	st, err := store.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	if err := st.UpsertLibrary(store.LibItem{
		ID: "m1", Title: "电影", MediaType: "movie", FileName: "m1.mkv", Size: 1 << 30,
	}); err != nil {
		t.Fatal(err)
	}
	now := time.Now()
	_ = st.SetUserProgress("u1", "m1", 1800, 3600, now)
	tr := true
	_ = st.SetUserFlag("u1", "m1", &tr, nil)

	s := &Server{st: st}
	c1 := s.libraryCardsFor("u1")
	c2 := s.libraryCardsFor("u2")
	if len(c1) != 1 || len(c2) != 1 {
		t.Fatalf("cards = %d / %d", len(c1), len(c2))
	}
	if c1[0].PlayPos != 1800 || !c1[0].Favorite {
		t.Fatalf("u1 card = %+v", c1[0])
	}
	if c2[0].PlayPos != 0 || c2[0].Favorite {
		t.Fatalf("u2 must not see u1 progress/favorite: %+v", c2[0])
	}
	// A progress write invalidates the cached cards of that user only.
	_ = st.SetUserProgress("u1", "m1", 2000, 3600, now)
	s.bumpUserProgress("u1")
	c1 = s.libraryCardsFor("u1")
	if c1[0].PlayPos != 2000 {
		t.Fatalf("cached card not refreshed: %+v", c1[0])
	}
	// Continue watching only lists partially watched cards for the asking user.
	req := httptest.NewRequest("GET", "/api/library/continue", nil)
	req = req.WithContext(context.WithValue(req.Context(), authCtxKey{}, &authIdentity{User: &store.User{ID: "u1"}}))
	rr := httptest.NewRecorder()
	s.handleContinue(rr, req)
	if rr.Code != 200 || !strings.Contains(rr.Body.String(), `"playPos":2000`) {
		t.Fatalf("continue response = %d %s", rr.Code, rr.Body.String())
	}
	req2 := httptest.NewRequest("GET", "/api/library/continue", nil)
	req2 = req2.WithContext(context.WithValue(req2.Context(), authCtxKey{}, &authIdentity{User: &store.User{ID: "u2"}}))
	rr2 := httptest.NewRecorder()
	s.handleContinue(rr2, req2)
	if strings.Contains(rr2.Body.String(), `"playPos"`) {
		t.Fatalf("u2 must not see u1 continue list: %s", rr2.Body.String())
	}
}
