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
	InfoHash      string  `json:"info_hash"`
	Name          string  `json:"name"`
	Status        int     `json:"status"`
	StatusText    string  `json:"statusText"`
	DisplayStatus string  `json:"displayStatus"`
	Percent       float64 `json:"percent"`
	Size          int64   `json:"size"`
	FileID        string  `json:"fileId"`
	CID           string  `json:"cid"` // wp_path_id (save directory)
	URL           string  `json:"url"`
}

func (t OfflineTask) Done() bool {
	if strings.EqualFold(t.DisplayStatus, "finished") || t.StatusText == "下载成功" {
		return true
	}
	return t.Status == 2 || (t.Status >= 10 && t.Status <= 11) || (t.Status != -1 && t.Percent >= 100)
}

func (t OfflineTask) Failed() bool {
	return t.Status == -1 || strings.EqualFold(t.DisplayStatus, "failed")
}

func (t OfflineTask) FailReason() string {
	if t.StatusText != "" {
		return t.StatusText
	}
	return "任务失败"
}

type rawOfflineTask struct {
	InfoHash   string    `json:"info_hash"`
	Name       string    `json:"name"`
	Status     flexInt   `json:"status"`
	StatusText string    `json:"status_text"`
	DispStatus string    `json:"display_status"`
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
		StatusText: r.StatusText, DisplayStatus: r.DispStatus,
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
	if c, ok := m["errcode"]; ok {
		return fmt.Sprintf("errcode=%v", c)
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
	return c.ListOfflineTasksPage(ctx, 1, 50)
}

// ListOfflineTasksPage fetches one page of cloud-download tasks and surfaces
// API-level errors (expired cookie, WAF/sign rejection) instead of returning
// an empty list that callers would mistake for "task not found".
func (c *Client) ListOfflineTasksPage(ctx context.Context, page, pageSize int) ([]OfflineTask, error) {
	if page < 1 {
		page = 1
	}
	if pageSize < 1 || pageSize > 200 {
		pageSize = 50
	}
	q := url.Values{
		"ac": {"task_lists"}, "page": {strconv.Itoa(page)},
		"page_size": {strconv.Itoa(pageSize)}, "stat": {"0"},
	}
	b, err := c.do(ctx, "GET", "https://clouddownload.115.com/web/", q, nil, map[string]string{
		"Referer": "https://clouddownload.115.com/",
	}, true)
	if err != nil {
		return nil, err
	}
	var m map[string]any
	if err := json.Unmarshal(b, &m); err != nil {
		return nil, fmt.Errorf("115 云下载列表解析失败: %w", err)
	}
	if state, hasState := m["state"]; hasState && !jsonStateOK(m) {
		return nil, errors.New("115 云下载列表返回异常：" + jsonErrMsg(m) + fmt.Sprintf(" (state=%v)", state))
	}
	tasks := m["tasks"]
	if tasks == nil {
		if dm, ok := m["data"].(map[string]any); ok {
			tasks = dm["tasks"]
		}
	}
	arr, _ := tasks.([]any)
	res := make([]OfflineTask, 0, len(arr))
	for _, it := range arr {
		im, ok := it.(map[string]any)
		if !ok {
			continue
		}
		rawB, err := json.Marshal(im)
		if err != nil {
			continue
		}
		var rt rawOfflineTask
		if err := json.Unmarshal(rawB, &rt); err != nil {
			// One malformed task must not hide every other task.
			continue
		}
		res = append(res, rt.convert())
	}
	return res, nil
}

func minLen(a, b int) int {
	if a < b {
		return a
	}
	return b
}
