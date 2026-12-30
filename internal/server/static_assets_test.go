package server

import (
	"io/fs"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"meta/web"
)

func TestInjectAssetVersion(t *testing.T) {
	in := `<link rel="stylesheet" href="/style.css" /><script src="/app.js"></script><a href="https://example.com/a.js">x</a>`
	out := string(injectAssetVersion([]byte(in)))
	if !strings.Contains(out, `href="/style.css?v=`+Version+`"`) || !strings.Contains(out, `src="/app.js?v=`+Version+`"`) {
		t.Fatalf("assets not versioned: %s", out)
	}
	if !strings.Contains(out, `href="https://example.com/a.js"`) {
		t.Fatalf("external URL should stay untouched: %s", out)
	}
}

func TestServeStaticAssetNoCacheAndVersionedIndex(t *testing.T) {
	sub, err := fs.Sub(web.Files, ".")
	if err != nil {
		t.Fatal(err)
	}
	rr := httptest.NewRecorder()
	serveStaticAsset(rr, httptest.NewRequest(http.MethodGet, "/app.js", nil), sub, "app.js")
	if rr.Code != http.StatusOK {
		t.Fatalf("app.js status = %d", rr.Code)
	}
	if cc := rr.Header().Get("Cache-Control"); cc != "no-cache" {
		t.Fatalf("app.js Cache-Control = %q, want no-cache", cc)
	}

	rr = httptest.NewRecorder()
	serveStaticAsset(rr, httptest.NewRequest(http.MethodGet, "/", nil), sub, "index.html")
	if rr.Code != http.StatusOK || !strings.Contains(rr.Body.String(), "/app.js?v="+Version) {
		t.Fatalf("index.html not versioned: code=%d", rr.Code)
	}
	if cc := rr.Header().Get("Cache-Control"); cc != "no-cache" {
		t.Fatalf("index.html Cache-Control = %q, want no-cache", cc)
	}
}
