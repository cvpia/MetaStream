package pan115

import (
	"encoding/json"
	"testing"
)

func TestShareItemMixedCIDFIDTypes(t *testing.T) {
	body := `{"state":true,"data":{"list":[
		{"cid":3552547473119511954,"n":"文件夹A","s":"3989610707","fc":0},
		{"cid":"3573341940424377387","fid":3590000000000000001,"n":"视频1.mp4","s":12345,"fc":"1"},
		{"cid":"3573341940424377388","fid":"3590000000000000002","n":"视频2.mkv","s":"222","fc":1}
	]}}`
	var out struct {
		basicResp
		Data struct {
			List []ShareItem `json:"list"`
		} `json:"data"`
	}
	if err := json.Unmarshal([]byte(body), &out); err != nil {
		t.Fatalf("unmarshal failed: %v", err)
	}
	if len(out.Data.List) != 3 {
		t.Fatalf("want 3 items, got %d", len(out.Data.List))
	}
	if got := out.Data.List[0].CID; got != "3552547473119511954" {
		t.Fatalf("numeric cid mismatch: %q", got)
	}
	if out.Data.List[0].FID != "" {
		t.Fatalf("folder FID should be empty, got %q", out.Data.List[0].FID)
	}
	if got := out.Data.List[1].FID; got != "3590000000000000001" {
		t.Fatalf("numeric fid mismatch: %q", got)
	}
	if out.Data.List[1].IsFile != 1 || int64(out.Data.List[1].Size) != 12345 {
		t.Fatalf("fc/size parse mismatch: %+v", out.Data.List[1])
	}
}

func TestFileEntryMixedTypes(t *testing.T) {
	body := `[{"fid":3525711208831256278,"cid":3460719411000772008,"n":"a.mkv","s":"123456","pc":"abc","ico":"mkv"},
	          {"cid":"3460719411000772099","n":"dir","pc":"fxyz"}]`
	var entries []FileEntry
	if err := json.Unmarshal([]byte(body), &entries); err != nil {
		t.Fatalf("FileEntry unmarshal failed: %v", err)
	}
	if entries[0].FID != "3525711208831256278" || entries[0].CID != "3460719411000772008" || entries[0].Size != 123456 {
		t.Fatalf("unexpected entry: %+v", entries[0])
	}
	if entries[1].FID != "" || entries[1].CID != "3460719411000772099" {
		t.Fatalf("unexpected folder entry: %+v", entries[1])
	}
}

func TestOfflineTaskStatusAndFailureFields(t *testing.T) {
	raw := `{"tasks":[
		{"info_hash":"abc","status":2,"status_text":"下载成功","display_status":"finished","percentDone":"100","file_id":"111","wp_path_id":"222"},
		{"info_hash":"def","status":-1,"status_text":"下载失败","display_status":"failed","percentDone":35.5,"file_id":"","wp_path_id":"333"},
		{"info_hash":"ghi","status":1,"status_text":"下载中","display_status":"downloading","percentDone":"12.5","wp_path_id":"444"}
	]}`
	var payload struct {
		Tasks []rawOfflineTask `json:"tasks"`
	}
	if err := json.Unmarshal([]byte(raw), &payload); err != nil {
		t.Fatalf("unmarshal tasks: %v", err)
	}
	if len(payload.Tasks) != 3 {
		t.Fatalf("want 3 tasks, got %d", len(payload.Tasks))
	}
	done := payload.Tasks[0].convert()
	if !done.Done() || done.Failed() || done.CID != "222" || done.FileID != "111" {
		t.Fatalf("done task mismatch: %+v", done)
	}
	failed := payload.Tasks[1].convert()
	if !failed.Failed() || failed.FailReason() != "下载失败" {
		t.Fatalf("failed task mismatch: %+v", failed)
	}
	down := payload.Tasks[2].convert()
	if down.Done() || down.Failed() || down.Percent != 12.5 {
		t.Fatalf("downloading task mismatch: %+v", down)
	}
}

func TestFlexStrEscapesAndNumbers(t *testing.T) {
	var s flexStr
	if err := json.Unmarshal([]byte(`"a\"b"`), &s); err != nil || string(s) != `a"b` {
		t.Fatalf("escaped string failed: %q err=%v", s, err)
	}
	if err := json.Unmarshal([]byte(`0`), &s); err != nil || string(s) != "0" {
		t.Fatalf("zero failed: %q err=%v", s, err)
	}
}
