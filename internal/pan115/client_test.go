package pan115

import (
	"context"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"testing"
	"time"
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

func TestDeleteFilesUsesFidArrayAndRetriesBusy(t *testing.T) {
	old := deleteRetryBase
	deleteRetryBase = 5 * time.Millisecond
	defer func() { deleteRetryBase = old }()

	var forms []url.Values
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if err := r.ParseForm(); err != nil {
			t.Errorf("parse form: %v", err)
		}
		forms = append(forms, r.PostForm)
		w.Header().Set("Content-Type", "application/json")
		if len(forms) == 1 {
			_, _ = io.WriteString(w, `{"state":false,"errno":990009,"error":"删除操作尚未执行完成，请稍后再试！"}`)
			return
		}
		_, _ = io.WriteString(w, `{"state":true,"errno":""}`)
	}))
	defer srv.Close()

	c := New("UID=u; CID=c; SEID=s")
	err := c.deleteFilesAt(context.Background(), srv.URL, "123", []string{"11", "22", "11", "0", ""})
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if len(forms) != 2 {
		t.Fatalf("expected 2 attempts, got %d", len(forms))
	}
	f := forms[1]
	if got := f.Get("pid"); got != "123" {
		t.Fatalf("pid = %q, want 123", got)
	}
	fids := f["fid[]"]
	if len(fids) != 2 || fids[0] != "11" || fids[1] != "22" {
		t.Fatalf("fid[] = %v, want [11 22]", fids)
	}
	if _, ok := f["fid"]; ok {
		t.Fatalf("plain fid field must not be sent: %v", f)
	}
}

func TestDeleteFilesTreatsAlreadyDeletedAsSuccess(t *testing.T) {
	calls := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, `{"state":false,"errno":231011,"error":"文件已删除，请勿重复操作"}`)
	}))
	defer srv.Close()

	c := New("UID=u; CID=c; SEID=s")
	if err := c.deleteFilesAt(context.Background(), srv.URL, "0", []string{"11"}); err != nil {
		t.Fatalf("already-deleted should be success, got %v", err)
	}
	if calls != 1 {
		t.Fatalf("expected 1 call, got %d", calls)
	}
}

func TestDeleteFilesReturnsNonRetryableAPIError(t *testing.T) {
	calls := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, `{"state":false,"errno":990002,"error":"参数错误。"}`)
	}))
	defer srv.Close()

	c := New("UID=u; CID=c; SEID=s")
	err := c.deleteFilesAt(context.Background(), srv.URL, "0", []string{"11"})
	if err == nil {
		t.Fatal("expected error")
	}
	var ce *CodeError
	if !errors.As(err, &ce) || ce.Code != 990002 {
		t.Fatalf("expected CodeError 990002, got %v", err)
	}
	if calls != 1 {
		t.Fatalf("non-retryable error must not be retried, got %d calls", calls)
	}
}
