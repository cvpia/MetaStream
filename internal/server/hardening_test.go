package server

import (
	"net/http/httptest"
	"path/filepath"
	"testing"

	"meta/internal/store"
)

func TestClientIPOnlyTrustsForwardedForFromTrustedProxy(t *testing.T) {
	// Direct LAN client spoofing X-Forwarded-For must not change its identity.
	req := httptest.NewRequest("GET", "http://nas.local/", nil)
	req.RemoteAddr = "192.168.1.50:1234"
	req.Header.Set("X-Forwarded-For", "203.0.113.9")
	if got := clientIP(req); got != "192.168.1.50" {
		t.Fatalf("untrusted peer XFF must be ignored, got %q", got)
	}

	// Loopback proxy: take the right-most untrusted hop, not the spoofable first.
	req = httptest.NewRequest("GET", "http://nas.local/", nil)
	req.RemoteAddr = "127.0.0.1:1234"
	req.Header.Set("X-Forwarded-For", "203.0.113.9, 198.51.100.7")
	if got := clientIP(req); got != "198.51.100.7" {
		t.Fatalf("expected right-most untrusted hop, got %q", got)
	}

	req = httptest.NewRequest("GET", "http://nas.local/", nil)
	req.RemoteAddr = "[::1]:1234"
	req.Header.Set("X-Forwarded-For", "198.51.100.7")
	if got := clientIP(req); got != "198.51.100.7" {
		t.Fatalf("expected forwarded ip from loopback proxy, got %q", got)
	}
}

func TestLoginRateLimitActuallyBlocksAfterFiveFailures(t *testing.T) {
	const ip = "198.51.100.200"
	clearLoginFails(ip)
	t.Cleanup(func() { clearLoginFails(ip) })
	for i := 0; i < 5; i++ {
		recordLoginFail(ip)
	}
	if secs := loginBlocked(ip); secs <= 0 {
		t.Fatalf("expected ip to be blocked after 5 failures, got %d", secs)
	}
	clearLoginFails(ip)
	if secs := loginBlocked(ip); secs != 0 {
		t.Fatalf("expected block cleared, got %d", secs)
	}
}

func TestStoreGetLibItemAndRevision(t *testing.T) {
	st, err := store.Open(filepath.Join(t.TempDir(), "config.json"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	rev0 := st.Revision()
	if _, ok := st.GetLibItem("missing"); ok {
		t.Fatal("unexpected item")
	}
	item := store.LibItem{ID: "a1", Title: "测试", Genres: []string{"剧情"}}
	if err := st.UpsertLibrary(item); err != nil {
		t.Fatal(err)
	}
	if st.Revision() == rev0 {
		t.Fatal("revision should advance after mutation")
	}
	got, ok := st.GetLibItem("a1")
	if !ok || got.Title != "测试" {
		t.Fatalf("GetLibItem failed: %+v ok=%v", got, ok)
	}
	// Returned copy must not alias the stored slice.
	got.Genres[0] = "mutated"
	again, _ := st.GetLibItem("a1")
	if len(again.Genres) == 0 || again.Genres[0] != "剧情" {
		t.Fatalf("GetLibItem returned aliased slice: %+v", again.Genres)
	}
}
