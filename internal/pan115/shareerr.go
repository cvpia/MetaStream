package pan115

import (
	"errors"
	"fmt"
	"strings"
)

// 115 share-level permanent failure codes: retrying the same share never works.
var deadShareCodes = map[int64]string{
	4100068: "分享链接接收人数已达上限（已被 115 作废）",
	4100010: "分享已被发布者取消",
	4100018: "分享链接已过期",
}

// FriendlyShareErr turns 115 share errors into actionable Chinese messages.
func FriendlyShareErr(err error) error {
	if err == nil {
		return nil
	}
	var ce *CodeError
	if errors.As(err, &ce) {
		if msg, ok := deadShareCodes[ce.Code]; ok {
			return &CodeError{Code: ce.Code, Msg: msg}
		}
	}
	return err
}

// IsDeadShareErr reports whether a 115 share failed because the share link itself
// is permanently invalid (cancelled / expired / receiver-count cap reached), as
// opposed to transient network or rate-limit failures.
func IsDeadShareErr(err error) bool {
	if err == nil {
		return false
	}
	var ce *CodeError
	if errors.As(err, &ce) {
		if _, ok := deadShareCodes[ce.Code]; ok {
			return true
		}
	}
	msg := err.Error()
	for _, kw := range []string{
		"超出接收次数", "分享已取消", "链接已过期", "分享链接已失效",
		"分享不存在", "分享已被删除", "分享已删除",
	} {
		if strings.Contains(msg, kw) {
			return true
		}
	}
	// Wrapped errors carrying the numeric code in text form.
	for code := range deadShareCodes {
		if strings.Contains(msg, fmt.Sprintf("code=%d", code)) {
			return true
		}
	}
	return false
}
