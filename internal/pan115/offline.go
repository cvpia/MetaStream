package pan115

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"strconv"
	"strings"
)

// flexFloat tolerates JSON numbers and numeric strings (115 percentDone).
type flexFloat float64

func (f *flexFloat) UnmarshalJSON(b []byte) error {
	s := strings.Trim(string(b), `"`)
	if s == "" || s == "null" {
		*f = 0
		return nil
	}
	v, err := strconv.ParseFloat(s, 64)
	if err != nil {
		*f = 0
		return nil
	}
	*f = flexFloat(v)
	return nil
}

// OfflineTask is one 115 cloud-download (云下载 / 离线下载) task.
// Status: 0 waiting, 1 downloading, 2 finished, 4 finding resources, -1 failed.
type OfflineTask struct {
	InfoHash string  `json:"info_hash"`
	Name     string  `json:"name"`
	Status   int     `json:"status"`
	Percent  float64 `json:"percent"`
	Size     int64   `json:"size"`
	FileID   string  `json:"fileId"`
	CID      string  `json:"cid"`
	URL      string  `json:"url"`
}

func (t OfflineTask) Done() bool {
	return t.Status == 2 || (t.Status >= 10 && t.Status <= 11) || (t.Status != -1 && t.Percent >= 100)
}

func (t OfflineTask) Failed() bool { return t.Status == -1 }

type rawOfflineTask struct {
	InfoHash   string    `json:"info_hash"`
	Name       string    `json:"name"`
	Status     flexInt   `json:"status"`
	Percent    flexFloat `json:"percentDone"`
	PercentAlt flexFloat `json:"percent"`
	Size       flexInt   `json:"size"`
	FileID     flexStr   `json:"file_id"`
	FileIDAlt  flexStr   `json:"fileId"`
	CID        flexStr   `json:"wp_path_id"`
	CIDAlt     flexStr   `json:"cid"`
	URL        string    `json:"url"`
}

func (r rawOfflineTask) convert() OfflineTask {
	t := OfflineTask{
		InfoHash: r.InfoHash, Name: r.Name, Status: int(r.Status),
		Percent: float64(r.Percent), Size: int64(r.Size),
		FileID: string(r.FileID), CID: string(r.CID), URL: r.URL,
	}
	if t.Percent == 0 {
		t.Percent = float64(r.PercentAlt)
	}
	if t.FileID == "" || t.FileID == "0" {
		t.FileID = string(r.FileIDAlt)
	}
	if t.CID == "" || t.CID == "0" {
		t.CID = string(r.CIDAlt)
	}
	return t
}

func jsonStateOK(m map[string]any) bool {
	v, ok := m["state"]
	if !ok {
		// some endpoints omit state and only return errno
		if e, ok := m["errno"]; ok {
			switch n := e.(type) {
			case float64:
				return n == 0
			}
		}
		return false
	}
	switch s := v.(type) {
	case bool:
		return s
	case float64:
		return s == 1
	case string:
		return s == "1" || strings.EqualFold(s, "true")
	}
	return false
}

func jsonErrMsg(m map[string]any) string {
	for _, k := range []string{"error_msg", "message", "msg", "error"} {
		if s, ok := m[k].(string); ok && strings.TrimSpace(s) != "" {
			return strings.TrimSpace(s)
		}
	}
	if c, ok := m["errno"]; ok {
		return fmt.Sprintf("code=%v", c)
	}
	if c, ok := m["code"]; ok {
		return fmt.Sprintf("code=%v", c)
	}
	return "请求失败"
}

func extractInfoHash(m map[string]any) string {
	if s, ok := m["info_hash"].(string); ok && s != "" {
		return s
	}
	switch d := m["data"].(type) {
	case map[string]any:
		if s, ok := d["info_hash"].(string); ok && s != "" {
			return s
		}
	case []any:
		for _, it := range d {
			if im, ok := it.(map[string]any); ok {
				if s, ok := im["info_hash"].(string); ok && s != "" {
					return s
				}
			}
		}
	}
	return ""
}

// AddOfflineURL pushes a magnet / http / ed2k link to 115 cloud download and
// saves into targetCID (or the account default offline directory when empty).
// It uses the plaintext web endpoint and falls back to the legacy lixian endpoint.
func (c *Client) AddOfflineURL(ctx context.Context, rawURL, targetCID string) (string, error) {
	rawURL = strings.TrimSpace(rawURL)
	if rawURL == "" {
		return "", errors.New("链接为空")
	}
	if targetCID == "" {
		targetCID = "0"
	}
	headers := map[string]string{
		"Origin":  "https://clouddownload.115.com",
		"Referer": "https://clouddownload.115.com/",
	}

	// 1) clouddownload.115.com/web/?ac=add_task_url
	form := url.Values{"url": {rawURL}, "wp_path_id": {targetCID}, "ac": {"add_task_url"}}
	q := url.Values{"ac": {"add_task_url"}}
	b, err1 := c.do(ctx, "POST", "https://clouddownload.115.com/web/", q, form, headers, true)
	if err1 == nil {
		var m map[string]any
		if json.Unmarshal(b, &m) == nil {
			if jsonStateOK(m) {
				return extractInfoHash(m), nil
			}
			err1 = errors.New(jsonErrMsg(m))
		} else {
			err1 = fmt.Errorf("115 响应解析失败: %s", strings.TrimSpace(string(b[:minLen(len(b), 160)])))
		}
	}

	// 2) fallback: lixian.115.com legacy endpoint
	q2 := url.Values{"ct": {"task_add_url"}, "ac": {"task_add_url"}}
	h2 := map[string]string{"Origin": "https://lixian.115.com", "Referer": "https://lixian.115.com/"}
	b, err2 := c.do(ctx, "POST", "https://lixian.115.com/lixian/", q2, form, h2, true)
	if err2 == nil {
		var m map[string]any
		if json.Unmarshal(b, &m) == nil {
			if jsonStateOK(m) {
				return extractInfoHash(m), nil
			}
			err2 = errors.New(jsonErrMsg(m))
		} else {
			err2 = errors.New("115 响应解析失败")
		}
	}
	return "", fmt.Errorf("推送 115 云下载失败：%v；%v", err1, err2)
}

// ListOfflineTasks returns the first page of the user's cloud-download tasks.
func (c *Client) ListOfflineTasks(ctx context.Context) ([]OfflineTask, error) {
	q := url.Values{"ac": {"task_lists"}, "page": {"1"}, "page_size": {"30"}, "stat": {"0"}}
	b, err := c.do(ctx, "GET", "https://clouddownload.115.com/web/", q, nil, map[string]string{
		"Referer": "https://clouddownload.115.com/",
	}, true)
	if err != nil {
		return nil, err
	}
	var out struct {
		State  any              `json:"state"`
		Tasks  []rawOfflineTask `json:"tasks"`
		Errno  flexInt          `json:"errno"`
		ErrMsg string           `json:"error_msg"`
		Msg    string           `json:"message"`
	}
	if err := json.Unmarshal(b, &out); err != nil {
		return nil, fmt.Errorf("115 云下载列表解析失败: %w", err)
	}
	tasks := out.Tasks
	if len(tasks) == 0 {
		// tolerate nested data.tasks shape
		var alt struct {
			Data struct {
				Tasks []rawOfflineTask `json:"tasks"`
			} `json:"data"`
		}
		if json.Unmarshal(b, &alt) == nil && len(alt.Data.Tasks) > 0 {
			tasks = alt.Data.Tasks
		}
	}
	res := make([]OfflineTask, 0, len(tasks))
	for _, t := range tasks {
		res = append(res, t.convert())
	}
	return res, nil
}

func minLen(a, b int) int {
	if a < b {
		return a
	}
	return b
}
