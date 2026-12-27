package pan115

import (
	"context"
	"net/http"
	"net/http/httptest"
	"net/url"
	"testing"
)

func TestDoAllowsUserAgentOverride(t *testing.T) {
	var gotUA string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotUA = r.Header.Get("User-Agent")
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"state":true}`))
	}))
	defer srv.Close()

	c := New("UID=u; CID=c; SEID=s")
	custom := "Mozilla/5.0 (Linux; Android 14) Mobile Safari/537.36"
	if _, err := c.do(context.Background(), http.MethodGet, srv.URL, url.Values{}, nil, map[string]string{"User-Agent": custom}, true); err != nil {
		t.Fatal(err)
	}
	if gotUA != custom {
		t.Fatalf("expected custom User-Agent %q, got %q", custom, gotUA)
	}
}
