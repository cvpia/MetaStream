package pan115

import (
	"strings"
	"testing"
)

func TestParseDownURLBodyErrorWithEmptyArrayData(t *testing.T) {
	body := []byte(`{"state":false,"error":"请重新登录","errno":99,"request":"/app/chrome/downurl","data":[]}`)
	_, err := parseDownURLBody(body, GenerateKey())
	if err == nil {
		t.Fatal("expected login error")
	}
	if strings.Contains(err.Error(), "unmarshal") {
		t.Fatalf("expected decoded API error, got json error: %v", err)
	}
	if !strings.Contains(err.Error(), "请重新登录") {
		t.Fatalf("expected 请重新登录 message, got %v", err)
	}
}

func TestParseDownURLBodyNonStringDataStates(t *testing.T) {
	key := GenerateKey()
	for _, tc := range []struct {
		name string
		body string
		want string
	}{
		{"rate_limit_array_data", `{"state":false,"error":"操作过于频繁，请稍后再试","errno":405,"data":[]}`, "操作过于频繁"},
		{"vip_required_array_data", `{"state":false,"message":"需要VIP权限","code":5100,"data":[]}`, "需要VIP权限"},
		{"ok_empty_array_data", `{"state":true,"data":[]}`, "下载链接为空"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			_, err := parseDownURLBody([]byte(tc.body), key)
			if err == nil || !strings.Contains(err.Error(), tc.want) {
				t.Fatalf("body %s -> err = %v, want containing %q", tc.body, err, tc.want)
			}
			if strings.Contains(err.Error(), "unmarshal") {
				t.Fatalf("should not leak json unmarshal error: %v", err)
			}
		})
	}
}
