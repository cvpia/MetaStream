package pan115

import (
	"errors"
	"testing"
)

func TestIsDeadShareErrAndFriendlyMessage(t *testing.T) {
	dead := []*CodeError{
		{Code: 4100068, Msg: "超出接收次数限制，分享链接已失效"},
		{Code: 4100010, Msg: "分享已取消"},
		{Code: 4100018, Msg: "链接已过期"},
	}
	for _, e := range dead {
		if !IsDeadShareErr(e) {
			t.Fatalf("expected code %d to be dead share", e.Code)
		}
		wrapped := errors.New("读取分享失败：" + e.Error())
		if !IsDeadShareErr(wrapped) {
			t.Fatalf("wrapped text of code %d should be detected", e.Code)
		}
		fe := FriendlyShareErr(e)
		if fe.Error() == e.Error() || !IsDeadShareErr(fe) {
			t.Fatalf("friendly message for %d should replace wording and stay dead: %v", e.Code, fe)
		}
	}
	alive := errors.New("115: 操作太频繁 (code=31061)")
	if IsDeadShareErr(alive) {
		t.Fatal("rate limit is transient, must not be treated as dead share")
	}
	if FriendlyShareErr(alive).Error() != alive.Error() {
		t.Fatal("non-dead error message should be preserved")
	}
}
