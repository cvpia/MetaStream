package pan115

import (
	"errors"
	"fmt"
	"testing"
)

func TestIsAuthError(t *testing.T) {
	authCases := []error{
		&CodeError{Code: 99, Msg: "请重新登录"},
		&CodeError{Code: 401, Msg: "unauthorized"},
		&CodeError{Code: 990001, Msg: "请先登录"},
		&CodeError{Code: 500, Msg: "登录已失效"},
		fmt.Errorf("wrap: %w", &CodeError{Code: 99, Msg: "请重新登录"}),
		errors.New("115: 请重新登录 (code=99)"),
		errors.New("115 云下载列表返回异常：请重新登录 (state=false)"),
	}
	for _, err := range authCases {
		if !IsAuthError(err) {
			t.Fatalf("expected auth error for %v", err)
		}
	}
	nonAuth := []error{
		nil,
		errors.New("115: 操作过于频繁，请稍后再试 (code=405)"),
		&CodeError{Code: 500, Msg: "服务器繁忙"},
		errors.New("context deadline exceeded"),
	}
	for _, err := range nonAuth {
		if IsAuthError(err) {
			t.Fatalf("did not expect auth error for %v", err)
		}
	}
}
