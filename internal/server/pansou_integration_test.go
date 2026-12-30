package server

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"

	"meta/internal/pan115"
	"meta/internal/store"
)

func TestPanSouSettingsAndBootstrap(t *testing.T) {
	var healthHits atomic.Int32
	ps := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/api/health" {
			healthHits.Add(1)
			_, _ = w.Write([]byte(`{"status":"ok"}`))
		} else {
			w.WriteHeader(404)
		}
	}))
	defer ps.Close()

	s := newTestServer(t, "")
	if err := s.st.CreateUser(newTestUser("root", store.RoleAdmin, true, true, true, "302")); err != nil {
		t.Fatal(err)
	}

	rr := httptest.NewRecorder()
	body := `{"baseUrl":"` + ps.URL + `","token":"ps-token"}`
	s.handleSavePanSou(rr, httptest.NewRequest(http.MethodPost, "/api/settings/pansou", strings.NewReader(body)))
	if rr.Code != 200 {
		t.Fatalf("save status=%d body=%s", rr.Code, rr.Body.String())
	}

	rr = httptest.NewRecorder()
	s.handleBootstrap(rr, httptest.NewRequest(http.MethodGet, "/api/bootstrap", nil))
	var boot bootstrapResp
	_ = json.Unmarshal(rr.Body.Bytes(), &boot)
	if boot.PanSou.BaseURL != ps.URL || boot.PanSou.EffectiveBase != ps.URL || !boot.PanSou.HasToken {
		t.Fatalf("bootstrap pansou = %+v", boot.PanSou)
	}
	if boot.PanSou.DefaultBase != "https://so.252035.xyz" {
		t.Fatalf("bootstrap pansou default = %q", boot.PanSou.DefaultBase)
	}

	// Re-saving without a token keeps the stored token; clearToken removes it.
	rr = httptest.NewRecorder()
	s.handleSavePanSou(rr, httptest.NewRequest(http.MethodPost, "/api/settings/pansou", strings.NewReader(`{"baseUrl":"`+ps.URL+`"}`)))
	if rr.Code != 200 || s.cfg().PanSou.Token != "ps-token" {
		t.Fatalf("blank token should keep existing token: status=%d token=%q", rr.Code, s.cfg().PanSou.Token)
	}
	rr = httptest.NewRecorder()
	s.handleSavePanSou(rr, httptest.NewRequest(http.MethodPost, "/api/settings/pansou", strings.NewReader(`{"baseUrl":"`+ps.URL+`","clearToken":true}`)))
	if rr.Code != 200 || s.cfg().PanSou.Token != "" {
		t.Fatalf("clearToken should wipe token: status=%d token=%q", rr.Code, s.cfg().PanSou.Token)
	}
	// Restore token for the health test below.
	rr = httptest.NewRecorder()
	s.handleSavePanSou(rr, httptest.NewRequest(http.MethodPost, "/api/settings/pansou", strings.NewReader(`{"baseUrl":"`+ps.URL+`","token":"ps-token"}`)))

	rr = httptest.NewRecorder()
	s.handleTestPanSou(rr, httptest.NewRequest(http.MethodPost, "/api/settings/pansou/test", strings.NewReader(`{}`)))
	if rr.Code != 200 || healthHits.Load() != 1 {
		t.Fatalf("test status=%d hits=%d body=%s", rr.Code, healthHits.Load(), rr.Body.String())
	}

	// Reject invalid URL.
	rr = httptest.NewRecorder()
	s.handleSavePanSou(rr, httptest.NewRequest(http.MethodPost, "/api/settings/pansou", strings.NewReader(`{"baseUrl":"ftp://bad"}`)))
	if rr.Code != 400 {
		t.Fatalf("expected 400, got %d", rr.Code)
	}
}

func TestFindResourcesMergesCueAndPanSou(t *testing.T) {
	var cueResolve atomic.Int32
	cue := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/v1/search":
			_, _ = w.Write([]byte(`{"items":[{"title":"蜘蛛侠","name":"蜘蛛侠 2002 2160p","year":2002,"ref":"cue-ref-1"}]}`))
		case "/v1/resolve":
			cueResolve.Add(1)
			_, _ = w.Write([]byte(`{"magnet":"magnet:?xt=urn:btih:` + strings.Repeat("a", 40) + `"}`))
		}
	}))
	defer cue.Close()

	ps := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/api/search" {
			w.WriteHeader(404)
			return
		}
		_, _ = w.Write([]byte(`{"total":2,"merged_by_type":{"115":[
			{"url":"https://115.com/s/ps1?password=1111","note":"蜘蛛侠 2002 2160p MKV","source":"plugin:gying"},
			{"url":"https://115.com/s/ps2?password=2222","note":"蜘蛛侠 2017 1080p","source":"tg:Lsp115"}
		]}}`))
	}))
	defer ps.Close()

	s := newTestServer(t, cue.URL)
	_ = s.st.Update(func(d *store.Data) { d.Config.PanSou.BaseURL = ps.URL; d.Config.PanSou.Disabled = false })

	rr := httptest.NewRecorder()
	s.handleFindResources(rr, httptest.NewRequest(http.MethodPost, "/api/resources/find",
		strings.NewReader(`{"title":"蜘蛛侠","year":2002,"tmdbId":71,"mediaType":"movie"}`)))
	if rr.Code != 200 {
		t.Fatalf("find status=%d body=%s", rr.Code, rr.Body.String())
	}
	var found struct {
		Candidates []struct {
			Total115    int `json:"total115"`
			TotalMagnet int `json:"totalMagnet"`
			Resources   []struct {
				ID       int    `json:"id"`
				AddedBy  string `json:"added_by"`
				ShareURL string `json:"share_link"`
			} `json:"resources"`
		} `json:"candidates"`
	}
	_ = json.Unmarshal(rr.Body.Bytes(), &found)
	if len(found.Candidates) != 1 || found.Candidates[0].TotalMagnet != 1 || found.Candidates[0].Total115 != 2 {
		t.Fatalf("unexpected merge: %+v", found.Candidates)
	}
	if cueResolve.Load() != 0 {
		t.Fatalf("find must not resolve Cue magnets: %d", cueResolve.Load())
	}

	panSouID, cueID := 0, 0
	for _, r := range found.Candidates[0].Resources {
		if r.AddedBy == "PanSou" && panSouID == 0 {
			panSouID = r.ID
		}
		if r.AddedBy == "Cue" && cueID == 0 {
			cueID = r.ID
		}
	}
	if panSouID == 0 || cueID == 0 {
		t.Fatalf("missing source markers: %+v", found.Candidates[0].Resources)
	}

	// PanSou share link resolves locally with ZERO Cue Resolve calls.
	rr = httptest.NewRecorder()
	linkBody, _ := json.Marshal(map[string]any{"resourceId": panSouID})
	s.handleResourceLink(rr, httptest.NewRequest(http.MethodPost, "/api/resources/link", strings.NewReader(string(linkBody))))
	var link struct {
		Link string `json:"link"`
	}
	_ = json.Unmarshal(rr.Body.Bytes(), &link)
	if !strings.Contains(link.Link, "115.com/s/ps") || cueResolve.Load() != 0 {
		t.Fatalf("pansou link=%s cueResolve=%d", link.Link, cueResolve.Load())
	}

	// Cue resource still uses lazy Resolve.
	rr = httptest.NewRecorder()
	linkBody, _ = json.Marshal(map[string]any{"resourceId": cueID})
	s.handleResourceLink(rr, httptest.NewRequest(http.MethodPost, "/api/resources/link", strings.NewReader(string(linkBody))))
	if cueResolve.Load() != 1 {
		t.Fatalf("expected 1 Cue resolve, got %d", cueResolve.Load())
	}
}

func TestPanSouFailureDoesNotBlockCue(t *testing.T) {
	cue := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/v1/search" {
			_, _ = w.Write([]byte(`{"items":[{"title":"蜘蛛侠","name":"蜘蛛侠 2002 1080p","ref":"r1"}]}`))
		}
	}))
	defer cue.Close()
	ps := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(503)
	}))
	defer ps.Close()

	s := newTestServer(t, cue.URL)
	_ = s.st.Update(func(d *store.Data) { d.Config.PanSou.BaseURL = ps.URL; d.Config.PanSou.Disabled = false })
	rr := httptest.NewRecorder()
	s.handleFindResources(rr, httptest.NewRequest(http.MethodPost, "/api/resources/find",
		strings.NewReader(`{"title":"蜘蛛侠","year":2002,"mediaType":"movie"}`)))
	if rr.Code != 200 || !strings.Contains(rr.Body.String(), "r1") {
		t.Fatalf("Cue result blocked by PanSou failure: %d %s", rr.Code, rr.Body.String())
	}
}

func TestPanSouTransferSkipsWhenNoExactMatch(t *testing.T) {
	c := mock115Share(t, map[string][]map[string]any{
		"0": {
			{"fid": "f1", "cid": "0", "n": "蜘蛛侠.2017.2160p.mkv", "fc": 1},
			{"fid": "f2", "cid": "0", "n": "蜘蛛侠.2002.预告片.mkv", "fc": 1},
		},
	})
	s := newTestServer(t, "")
	_ = s.st.Update(func(d *store.Data) {
		d.Config.Pan115.Cookie = "UID=1; CID=2; SEID=3"
	})
	s.pan115Factory = func(string) *pan115.Client { return c }

	r := httptest.NewRequest(http.MethodPost, "/api/transfer", nil)
	res, err := s.transferPanSouShare(r.Context(), r, transferReq{
		Title: "蜘蛛侠", Original: "Spider-Man", Year: 2002, MediaType: "movie",
		ShareLink: "https://115.com/s/abc?password=1234", SourceName: "PanSou",
	})
	if err != nil {
		t.Fatal(err)
	}
	if res["skipped"] != true {
		t.Fatalf("expected skip, got %+v", res)
	}
	if n, _ := res["count"].(int); n != 0 {
		t.Fatalf("expected 0 items, got %v", res["count"])
	}
	recs, _ := s.st.ListTransfers(10)
	if len(recs) != 0 {
		t.Fatalf("no transfer should be recorded, got %d", len(recs))
	}
}

func TestPanSouBuiltinDefaultAndDisable(t *testing.T) {
	s := newTestServer(t, "")
	// Fresh config has no custom address and is not disabled: the built-in
	// public instance must be used automatically.
	_ = s.st.Update(func(d *store.Data) {
		d.Config.PanSou = store.PanSou{}
	})
	if got := s.panSouClient().BaseURL(); got != "https://so.252035.xyz" {
		t.Fatalf("builtin pansou base = %q", got)
	}
	rr := httptest.NewRecorder()
	s.handleBootstrap(rr, httptest.NewRequest(http.MethodGet, "/api/bootstrap", nil))
	var boot bootstrapResp
	_ = json.Unmarshal(rr.Body.Bytes(), &boot)
	if boot.PanSou.BaseURL != "" || boot.PanSou.EffectiveBase != "https://so.252035.xyz" || boot.PanSou.Disabled {
		t.Fatalf("bootstrap default pansou = %+v", boot.PanSou)
	}

	// Explicit disable turns PanSou off.
	rr = httptest.NewRecorder()
	s.handleSavePanSou(rr, httptest.NewRequest(http.MethodPost, "/api/settings/pansou", strings.NewReader(`{"baseUrl":"","disabled":true}`)))
	if rr.Code != 200 {
		t.Fatalf("disable status=%d body=%s", rr.Code, rr.Body.String())
	}
	if s.panSouClient().Enabled() {
		t.Fatal("disabled PanSou should not be enabled")
	}
	if !strings.Contains(rr.Body.String(), "已禁用") {
		t.Fatalf("expected disabled message, got %s", rr.Body.String())
	}

	// Empty address with disabled=false falls back to the built-in instance.
	rr = httptest.NewRecorder()
	s.handleSavePanSou(rr, httptest.NewRequest(http.MethodPost, "/api/settings/pansou", strings.NewReader(`{"baseUrl":""}`)))
	if got := s.panSouClient().BaseURL(); got != "https://so.252035.xyz" {
		t.Fatalf("fallback pansou base = %q", got)
	}
}
