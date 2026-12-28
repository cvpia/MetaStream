package server

import (
	"bytes"
	"encoding/json"
	"image"
	"image/png"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"testing"
)

func tinyPNG(t *testing.T) []byte {
	t.Helper()
	var buf bytes.Buffer
	if err := png.Encode(&buf, image.NewRGBA(image.Rect(0, 0, 2, 2))); err != nil {
		t.Fatalf("encode png: %v", err)
	}
	return buf.Bytes()
}

func uploadBg(t *testing.T, s *Server, filename string, data []byte) *httptest.ResponseRecorder {
	t.Helper()
	var body bytes.Buffer
	mw := multipart.NewWriter(&body)
	fw, err := mw.CreateFormFile("file", filename)
	if err != nil {
		t.Fatalf("create form file: %v", err)
	}
	_, _ = fw.Write(data)
	_ = mw.Close()
	req := httptest.NewRequest(http.MethodPost, "/api/settings/ui/background", &body)
	req.Header.Set("Content-Type", mw.FormDataContentType())
	rec := httptest.NewRecorder()
	s.handleUIBackgroundUpload(rec, req)
	return rec
}

func TestUIBackgroundUploadServeDelete(t *testing.T) {
	s := newTestServer(t, "")
	pngData := tinyPNG(t)

	rec := uploadBg(t, s, "wallpaper.png", pngData)
	if rec.Code != 200 {
		t.Fatalf("upload status = %d, body=%s", rec.Code, rec.Body.String())
	}
	var up struct {
		OK bool `json:"ok"`
		UI struct {
			BgImage string `json:"bgImage"`
		} `json:"ui"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &up); err != nil || !up.OK || up.UI.BgImage == "" {
		t.Fatalf("unexpected upload response: %s", rec.Body.String())
	}

	// Save UI with a custom background color; bgImage must be preserved.
	saveBody := bytes.NewBufferString(`{"theme":"dark","accent":"#4c6ef5","bgColor":"#122033"}`)
	sreq := httptest.NewRequest(http.MethodPost, "/api/settings/ui", saveBody)
	srec := httptest.NewRecorder()
	s.handleSaveUI(srec, sreq)
	if srec.Code != 200 {
		t.Fatalf("save ui status = %d, body=%s", srec.Code, srec.Body.String())
	}
	var saved struct {
		UI struct {
			Theme   string `json:"theme"`
			Accent  string `json:"accent"`
			BgColor string `json:"bgColor"`
			BgImage string `json:"bgImage"`
		} `json:"ui"`
	}
	if err := json.Unmarshal(srec.Body.Bytes(), &saved); err != nil {
		t.Fatalf("decode save response: %v", err)
	}
	if saved.UI.BgColor != "#122033" || saved.UI.BgImage != up.UI.BgImage {
		t.Fatalf("unexpected saved ui: %+v", saved.UI)
	}

	// Serving the uploaded image returns the exact bytes and an image type.
	greq := httptest.NewRequest(http.MethodGet, "/api/ui/background?v="+up.UI.BgImage, nil)
	grec := httptest.NewRecorder()
	s.handleUIBackground(grec, greq)
	if grec.Code != 200 || grec.Header().Get("Content-Type") != "image/png" {
		t.Fatalf("get bg status=%d ct=%q", grec.Code, grec.Header().Get("Content-Type"))
	}
	if !bytes.Equal(grec.Body.Bytes(), pngData) {
		t.Fatal("served background bytes differ from upload")
	}

	// Invalid background color is rejected.
	badBody := bytes.NewBufferString(`{"theme":"dark","accent":"#4c6ef5","bgColor":"blue"}`)
	breq := httptest.NewRequest(http.MethodPost, "/api/settings/ui", badBody)
	brec := httptest.NewRecorder()
	s.handleSaveUI(brec, breq)
	if brec.Code != 400 {
		t.Fatalf("invalid bgColor should return 400, got %d", brec.Code)
	}

	// Non-image uploads are rejected.
	badUp := uploadBg(t, s, "note.txt", []byte("this is not an image"))
	if badUp.Code != 400 {
		t.Fatalf("non-image upload should return 400, got %d", badUp.Code)
	}

	// Deleting clears the token and removes the file.
	dreq := httptest.NewRequest(http.MethodDelete, "/api/settings/ui/background", nil)
	drec := httptest.NewRecorder()
	s.handleUIBackgroundDelete(drec, dreq)
	if drec.Code != 200 {
		t.Fatalf("delete status = %d, body=%s", drec.Code, drec.Body.String())
	}
	if got := s.cfg().UI.BgImage; got != "" {
		t.Fatalf("bgImage should be cleared, got %q", got)
	}
	grec2 := httptest.NewRecorder()
	s.handleUIBackground(grec2, httptest.NewRequest(http.MethodGet, "/api/ui/background", nil))
	if grec2.Code != 404 {
		t.Fatalf("after delete background should 404, got %d", grec2.Code)
	}
	// Custom background color survives image removal.
	if got := s.cfg().UI.BgColor; got != "#122033" {
		t.Fatalf("bgColor should persist after bg removal, got %q", got)
	}
}
