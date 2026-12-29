package store

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
)

func TestSQLiteMigrationAndPersistence(t *testing.T) {
	dir := t.TempDir()
	jsonPath := filepath.Join(dir, "config.json")
	seed := Data{
		Config: defaultConfig(),
		Library: []LibItem{
			{ID: "f1", Title: "测试电影", MediaType: "movie", PlayPos: 12, Genres: []string{"动画"}},
		},
	}
	seed.Config.Auth.PasswordHash = "hash"
	seed.Config.Play.STRMDir = "./custom-strm"
	b, _ := json.Marshal(seed)
	if err := os.WriteFile(jsonPath, b, 0o600); err != nil {
		t.Fatal(err)
	}

	st, err := Open(jsonPath)
	if err != nil {
		t.Fatalf("open sqlite: %v", err)
	}
	if _, err := os.Stat(jsonPath); !os.IsNotExist(err) {
		t.Fatalf("legacy json should be renamed to .bak, stat err=%v", err)
	}
	if _, err := os.Stat(jsonPath + ".bak"); err != nil {
		t.Fatalf("missing json backup: %v", err)
	}
	if got := st.Snapshot().Library; len(got) != 1 || got[0].PlayPos != 12 {
		t.Fatalf("migrated library mismatch: %+v", got)
	}
	if err := st.UpdateItem("f1", func(it *LibItem) { it.PlayPos = 345 }); err != nil {
		t.Fatal(err)
	}
	rec := &TransferRecord{Kind: "share", Title: "测试电影", MediaType: "movie", Category: "动画电影", PanPath: "/MetaStream/电影/动画电影/测试电影", Status: "completed", ItemCount: 1}
	if err := st.RecordTransfer(rec); err != nil || rec.ID == 0 {
		t.Fatalf("record transfer failed: id=%d err=%v", rec.ID, err)
	}
	_ = st.Close()

	st2, err := Open(jsonPath)
	if err != nil {
		t.Fatalf("reopen sqlite: %v", err)
	}
	defer st2.Close()
	snap := st2.Snapshot()
	if snap.Config.Play.STRMDir != "./custom-strm" || snap.Config.Auth.PasswordHash != "hash" {
		t.Fatalf("config not persisted: %+v", snap.Config.Play)
	}
	if len(snap.Library) != 1 || snap.Library[0].PlayPos != 345 {
		t.Fatalf("progress not persisted: %+v", snap.Library)
	}
	list, err := st2.ListTransfers(10)
	if err != nil || len(list) != 1 || list[0].Category != "动画电影" {
		t.Fatalf("transfer list mismatch: %+v err=%v", list, err)
	}
	st2.Stats()
}

func TestIncrementalPersistenceEquivalence(t *testing.T) {
	p := filepath.Join(t.TempDir(), "meta.db")
	st, err := Open(p)
	if err != nil {
		t.Fatal(err)
	}
	if err := st.UpsertLibrary(
		LibItem{ID: "a", Title: "A", MediaType: "movie", PlayPos: 1},
		LibItem{ID: "b", Title: "B", MediaType: "movie", PlayPos: 7},
	); err != nil {
		t.Fatal(err)
	}
	snap := st.Snapshot()
	if len(snap.Library) != 2 || snap.Library[0].ID != "b" || snap.Library[1].ID != "a" {
		t.Fatalf("batch prepend order mismatch: %+v", snap.Library)
	}
	if err := st.UpdateItem("a", func(it *LibItem) { it.PlayPos = 99 }); err != nil {
		t.Fatal(err)
	}
	if err := st.UpsertLibrary(LibItem{ID: "b", Title: "B2", MediaType: "movie"}); err != nil {
		t.Fatal(err)
	}
	cfg := st.ConfigSnapshot()
	cfg.UI.Accent = "#112233"
	if st.ConfigSnapshot().UI.Accent == "#112233" {
		t.Fatal("ConfigSnapshot must return an independent copy")
	}
	if err := st.Close(); err != nil {
		t.Fatal(err)
	}

	st2, err := Open(p)
	if err != nil {
		t.Fatal(err)
	}
	defer st2.Close()
	// Reload order follows added_at DESC, rowid DESC (b was inserted before a).
	lib := st2.Snapshot().Library
	if len(lib) != 2 || lib[0].ID != "a" || lib[0].PlayPos != 99 || lib[1].ID != "b" || lib[1].Title != "B2" || lib[1].PlayPos != 7 {
		t.Fatalf("incremental persistence mismatch: %+v", lib)
	}
	if err := st2.RemoveItem("a"); err != nil {
		t.Fatal(err)
	}
	if got := st2.Snapshot().Library; len(got) != 1 || got[0].ID != "b" {
		t.Fatalf("remove mismatch: %+v", got)
	}
}
