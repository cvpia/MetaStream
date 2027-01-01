package torznab

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

const sampleRSS = `<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:torznab="http://torznab.com/schemas/2015/feed">
<channel>
  <title>Indexer</title>
  <item>
    <title>Movie.Name.2026.2160p.WEB-DL.mkv</title>
    <link>https://example.invalid/download/1</link>
    <enclosure url="https://example.invalid/download/1.torrent" length="0" type="application/x-bittorrent"/>
    <size>45000000000</size>
    <torznab:attr name="magneturl" value="magnet:?xt=urn:btih:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&amp;dn=x"/>
    <torznab:attr name="seeders" value="42"/>
    <torznab:attr name="peers" value="60"/>
  </item>
  <item>
    <title>Movie.Name.2026.1080p</title>
    <link>https://example.invalid/download/2</link>
    <torznab:attr name="infohash" value="BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB"/>
  </item>
  <item>
    <title>No magnet item</title>
    <link>https://example.invalid/download/3</link>
  </item>
</channel>
</rss>`

func TestClientSearch(t *testing.T) {
	var gotQuery, gotKey string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotQuery = r.URL.Query().Get("q")
		gotKey = r.URL.Query().Get("apikey")
		if r.URL.Query().Get("t") != "search" {
			t.Errorf("t = %q", r.URL.Query().Get("t"))
		}
		w.Header().Set("Content-Type", "application/rss+xml")
		_, _ = w.Write([]byte(sampleRSS))
	}))
	defer srv.Close()

	c := New(srv.URL+"/api", "secret")
	items, err := c.Search(context.Background(), "Movie Name", 10)
	if err != nil {
		t.Fatal(err)
	}
	if gotQuery != "Movie Name" || gotKey != "secret" {
		t.Fatalf("query=%q key=%q", gotQuery, gotKey)
	}
	if len(items) != 2 {
		t.Fatalf("items = %d, want 2", len(items))
	}
	if items[0].Hash() != "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" || items[0].Seeders != 42 || items[0].Size != 45000000000 {
		t.Fatalf("item0 = %+v", items[0])
	}
	if !strings.HasPrefix(items[1].Magnet, "magnet:?xt=urn:btih:bbbb") || items[1].InfoHash != strings.Repeat("b", 40) {
		t.Fatalf("item1 = %+v", items[1])
	}
}

func TestClientSearchErrors(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, "bad apikey", http.StatusUnauthorized)
	}))
	defer srv.Close()
	if _, err := New(srv.URL, "x").Search(context.Background(), "q", 5); err == nil || !strings.Contains(err.Error(), "401") {
		t.Fatalf("expected 401 error, got %v", err)
	}
	if _, err := New("not a url", "").Search(context.Background(), "q", 5); err == nil {
		t.Fatal("expected url error")
	}
}
