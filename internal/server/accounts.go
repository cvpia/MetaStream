package server

import (
	"net/http"
	"strings"
	"time"

	"meta/internal/store"
)

// accountView is the admin-facing representation of an account (raw
// permission flags, no password material).
type accountView struct {
	ID           string    `json:"id"`
	Username     string    `json:"username"`
	Role         string    `json:"role"`
	CanAdd       bool      `json:"canAdd"`
	Allow302     bool      `json:"allow302"`
	AllowRelay   bool      `json:"allowRelay"`
	PlayMode     string    `json:"playMode"`
	ExpireAt     time.Time `json:"expireAt"`
	NeverExpires bool      `json:"neverExpires"`
	Expired      bool      `json:"expired"`
	Disabled     bool      `json:"disabled"`
	IsSelf       bool      `json:"isSelf"`
	CreatedAt    time.Time `json:"createdAt"`
	LastLoginAt  time.Time `json:"lastLoginAt,omitempty"`
}

func accountViewOf(u *store.User, selfID string) accountView {
	v := accountView{
		ID:          u.ID,
		Username:    u.Username,
		Role:        u.Role,
		CanAdd:      u.CanAdd,
		Allow302:    u.Allow302,
		AllowRelay:  u.AllowRelay,
		PlayMode:    u.PlayMode,
		ExpireAt:    u.ExpireAt,
		Expired:     u.Expired(time.Now()),
		Disabled:    u.Disabled,
		IsSelf:      u.ID == selfID,
		CreatedAt:   u.CreatedAt,
		LastLoginAt: u.LastLoginAt,
	}
	if u.Role == store.RoleAdmin {
		// 管理员账号永不过期：忽略历史数据里残留的到期时间。
		v.NeverExpires = true
		v.ExpireAt = time.Time{}
		v.Expired = false
	}
	return v
}

func normalizeRole(role string) (string, bool) {
	switch strings.TrimSpace(role) {
	case store.RoleAdmin:
		return store.RoleAdmin, true
	case store.RoleMember:
		return store.RoleMember, true
	case store.RoleGuest:
		return store.RoleGuest, true
	}
	return "", false
}

// parseAccountExpiry accepts RFC3339 / "YYYY-MM-DD HH:MM" / "YYYY-MM-DD".
// Date-only values expire at the end of that day (local time). An empty value
// returns the zero time (callers decide whether that is allowed); a past time
// is always rejected.
func parseAccountExpiry(raw string) (time.Time, string) {
	s := strings.TrimSpace(raw)
	if s == "" {
		return time.Time{}, ""
	}
	layouts := []string{time.RFC3339Nano, time.RFC3339, "2006-01-02T15:04:05", "2006-01-02T15:04", "2006-01-02"}
	var t time.Time
	for _, layout := range layouts {
		if v, err := time.ParseInLocation(layout, s, time.Local); err == nil {
			t = v
			if layout == "2006-01-02" {
				t = t.Add(24*time.Hour - time.Second)
			}
			break
		}
	}
	if t.IsZero() {
		return time.Time{}, "到期时间格式应为 YYYY-MM-DD"
	}
	if !t.After(time.Now()) {
		return time.Time{}, "到期时间必须晚于当前时间"
	}
	return t, ""
}

// applyRolePerms folds the role with the per-account switches so guest/admin
// accounts can never carry contradictory flags. Members only get the playback
// permissions an admin explicitly ticks.
func applyRolePerms(u *store.User, canAdd, allowRelay, allow302 bool) {
	switch u.Role {
	case store.RoleAdmin:
		u.CanAdd = true
		u.Allow302 = true
		u.AllowRelay = true
	case store.RoleGuest:
		u.CanAdd = false
		u.Allow302 = false
		u.AllowRelay = false
		u.PlayMode = "302"
	default:
		u.CanAdd = canAdd
		u.Allow302 = allow302
		u.AllowRelay = allowRelay
		switch {
		case !allow302 && allowRelay:
			u.PlayMode = "relay"
		case !allowRelay:
			u.PlayMode = "302"
		case u.PlayMode != "relay":
			u.PlayMode = "302"
		}
	}
	if u.PlayMode != "relay" {
		u.PlayMode = "302"
	}
}

// expireLogValue renders the expiry for audit logs; admins never expire.
func expireLogValue(u *store.User) string {
	if u == nil || u.Role == store.RoleAdmin || u.ExpireAt.IsZero() {
		return "never"
	}
	return u.ExpireAt.Format(time.RFC3339)
}

func (s *Server) requireAdmin(w http.ResponseWriter, r *http.Request) *authIdentity {
	id := s.currentIdentity(r)
	if !id.IsAdmin() {
		writeErr(w, 403, "仅管理员可管理账号")
		return nil
	}
	return id
}

func adminActive(u *store.User, now time.Time) bool {
	// 管理员账号永不过期，只要未被停用即为有效管理员。
	return u != nil && u.Role == store.RoleAdmin && !u.Disabled
}

// adminRemainsAfter reports whether, after replacing old with updated, at least
// one enabled admin account still exists.
func (s *Server) adminRemainsAfter(old, updated *store.User) bool {
	now := time.Now()
	n, err := s.st.CountActiveAdmins(now)
	if err != nil {
		return true // fail open on read errors; other guards still apply
	}
	others := n
	if adminActive(old, now) {
		others--
	}
	if adminActive(updated, now) {
		others++
	}
	return others >= 1
}

func (s *Server) isLastActiveAdmin(u *store.User) bool {
	now := time.Now()
	if !adminActive(u, now) {
		return false
	}
	n, err := s.st.CountActiveAdmins(now)
	return err == nil && n <= 1
}

func (s *Server) handleAccountsList(w http.ResponseWriter, r *http.Request) {
	id := s.requireAdmin(w, r)
	if id == nil {
		return
	}
	users, err := s.st.ListUsers()
	if err != nil {
		writeErr(w, 500, "读取账号列表失败")
		return
	}
	selfID := ""
	if id.User != nil {
		selfID = id.User.ID
	}
	list := make([]accountView, 0, len(users))
	for i := range users {
		list = append(list, accountViewOf(&users[i], selfID))
	}
	writeJSON(w, 200, map[string]any{"users": list, "selfId": selfID})
}

func (s *Server) handleAccountCreate(w http.ResponseWriter, r *http.Request) {
	idn := s.requireAdmin(w, r)
	if idn == nil {
		return
	}
	var in struct {
		Username   string `json:"username"`
		Password   string `json:"password"`
		Role       string `json:"role"`
		CanAdd     bool   `json:"canAdd"`
		Allow302   bool   `json:"allow302"`
		AllowRelay bool   `json:"allowRelay"`
		PlayMode   string `json:"playMode"`
		ExpireAt   string `json:"expireAt"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	name := strings.TrimSpace(in.Username)
	if !validUsername(name) {
		writeErr(w, 400, "用户名需为 2–32 位字母、数字、下划线、短横线或点")
		return
	}
	if msg := validatePassword(in.Password); msg != "" {
		writeErr(w, 400, msg)
		return
	}
	role := strings.TrimSpace(in.Role)
	if role == "" {
		role = store.RoleMember
	}
	role, ok := normalizeRole(role)
	if !ok {
		writeErr(w, 400, "角色只能是 admin / member / guest")
		return
	}
	var expireAt time.Time
	var emsg string
	if role != store.RoleAdmin {
		// 管理员账号永不过期，无需设置到期时间；成员/访客必须设置。
		expireAt, emsg = parseAccountExpiry(in.ExpireAt)
		if emsg != "" {
			writeErr(w, 400, emsg)
			return
		}
		if expireAt.IsZero() {
			writeErr(w, 400, "请设置账号到期时间")
			return
		}
	}
	if exist, err := s.st.GetUserByName(name); err == nil && exist != nil {
		writeErr(w, 409, "用户名已存在")
		return
	}
	salt := store.RandomHex(16)
	u := &store.User{
		ID:           store.RandomHex(8),
		Username:     name,
		PasswordHash: hashPasswordStrong(in.Password, salt),
		Salt:         salt,
		Role:         role,
		PlayMode:     strings.TrimSpace(in.PlayMode),
		ExpireAt:     expireAt,
		TokenVersion: 1,
		CreatedAt:    time.Now(),
	}
	applyRolePerms(u, in.CanAdd, in.AllowRelay, in.Allow302)
	if err := s.st.CreateUser(u); err != nil {
		writeErr(w, 500, "创建账号失败："+err.Error())
		return
	}
	fields := map[string]any{
		"username": u.Username, "role": u.Role, "canAdd": u.CanAdd,
		"allow302": u.Allow302, "allowRelay": u.AllowRelay,
		"expireAt": expireLogValue(u), "requestId": requestIDFrom(r),
	}
	if idn.User != nil {
		fields["operator"] = idn.User.Username
	}
	s.log().Info("audit", "管理员创建账号", fields)
	selfID := ""
	if idn.User != nil {
		selfID = idn.User.ID
	}
	writeJSON(w, 200, map[string]any{"ok": true, "user": accountViewOf(u, selfID)})
}

func (s *Server) handleAccountUpdate(w http.ResponseWriter, r *http.Request) {
	idn := s.requireAdmin(w, r)
	if idn == nil {
		return
	}
	targetID := r.PathValue("id")
	u, err := s.st.GetUser(targetID)
	if err != nil || u == nil {
		writeErr(w, 404, "账号不存在")
		return
	}
	orig := *u
	var in struct {
		Username   *string `json:"username"`
		Password   *string `json:"password"`
		Role       *string `json:"role"`
		CanAdd     *bool   `json:"canAdd"`
		Allow302   *bool   `json:"allow302"`
		AllowRelay *bool   `json:"allowRelay"`
		PlayMode   *string `json:"playMode"`
		Disabled   *bool   `json:"disabled"`
		ExpireAt   *string `json:"expireAt"`
	}
	if err := decodeBody(r, &in); err != nil {
		writeErr(w, 400, "请求格式错误")
		return
	}
	self := idn.User != nil && idn.User.ID == u.ID
	if in.Username != nil {
		name := strings.TrimSpace(*in.Username)
		if !validUsername(name) {
			writeErr(w, 400, "用户名需为 2–32 位字母、数字、下划线、短横线或点")
			return
		}
		if !strings.EqualFold(name, u.Username) {
			if exist, err := s.st.GetUserByName(name); err == nil && exist != nil && exist.ID != u.ID {
				writeErr(w, 409, "用户名已存在")
				return
			}
		}
		u.Username = name
	}
	if in.Role != nil {
		role, ok := normalizeRole(*in.Role)
		if !ok {
			writeErr(w, 400, "角色只能是 admin / member / guest")
			return
		}
		u.Role = role
	}
	if in.Disabled != nil {
		if *in.Disabled && self {
			writeErr(w, 400, "不能停用当前登录的账号")
			return
		}
		if *in.Disabled && !u.Disabled {
			u.TokenVersion++ // revoke the disabled account's sessions immediately
		}
		u.Disabled = *in.Disabled
	}
	if in.ExpireAt != nil {
		if u.Role == store.RoleAdmin {
			// 管理员永不过期，忽略传入的到期时间。
			u.ExpireAt = time.Time{}
		} else {
			expireAt, emsg := parseAccountExpiry(*in.ExpireAt)
			if emsg != "" {
				writeErr(w, 400, emsg)
				return
			}
			if expireAt.IsZero() {
				writeErr(w, 400, "请设置账号到期时间")
				return
			}
			u.ExpireAt = expireAt
		}
	}
	if u.Role == store.RoleAdmin {
		u.ExpireAt = time.Time{}
	} else if u.ExpireAt.IsZero() {
		// 由管理员降级为成员/访客时必须补设到期时间。
		writeErr(w, 400, "请设置账号到期时间")
		return
	}
	if in.Password != nil && *in.Password != "" {
		if msg := validatePassword(*in.Password); msg != "" {
			writeErr(w, 400, msg)
			return
		}
		salt := store.RandomHex(16)
		u.Salt = salt
		u.PasswordHash = hashPasswordStrong(*in.Password, salt)
		u.TokenVersion++
	}
	canAdd := u.CanAdd
	if in.CanAdd != nil {
		canAdd = *in.CanAdd
	}
	allowRelay := u.AllowRelay
	if in.AllowRelay != nil {
		allowRelay = *in.AllowRelay
	}
	allow302 := u.Allow302
	if in.Allow302 != nil {
		allow302 = *in.Allow302
	}
	if in.PlayMode != nil {
		mode := strings.TrimSpace(*in.PlayMode)
		if mode != "302" && mode != "relay" {
			writeErr(w, 400, "播放方式只能是 302 或 relay")
			return
		}
		u.PlayMode = mode
	}
	applyRolePerms(u, canAdd, allowRelay, allow302)
	if !s.adminRemainsAfter(&orig, u) {
		writeErr(w, 400, "至少需要保留一个启用状态的管理员账号")
		return
	}
	if err := s.st.UpdateUser(u); err != nil {
		writeErr(w, 500, "保存账号失败")
		return
	}
	fields := map[string]any{
		"username": u.Username, "role": u.Role, "canAdd": u.CanAdd,
		"allow302": u.Allow302, "allowRelay": u.AllowRelay, "disabled": u.Disabled,
		"expireAt": expireLogValue(u), "requestId": requestIDFrom(r),
	}
	if in.Password != nil && *in.Password != "" {
		fields["passwordReset"] = true
	}
	if idn.User != nil {
		fields["operator"] = idn.User.Username
	}
	s.log().Info("audit", "管理员修改账号", fields)
	selfID := ""
	if idn.User != nil {
		selfID = idn.User.ID
	}
	writeJSON(w, 200, map[string]any{"ok": true, "user": accountViewOf(u, selfID)})
}

func (s *Server) handleAccountDelete(w http.ResponseWriter, r *http.Request) {
	idn := s.requireAdmin(w, r)
	if idn == nil {
		return
	}
	targetID := r.PathValue("id")
	u, err := s.st.GetUser(targetID)
	if err != nil || u == nil {
		writeErr(w, 404, "账号不存在")
		return
	}
	if idn.User != nil && idn.User.ID == u.ID {
		writeErr(w, 400, "不能删除当前登录的账号")
		return
	}
	if s.isLastActiveAdmin(u) {
		writeErr(w, 400, "至少需要保留一个启用状态的管理员账号")
		return
	}
	if err := s.st.DeleteUser(u.ID); err != nil {
		writeErr(w, 500, "删除账号失败")
		return
	}
	fields := map[string]any{"username": u.Username, "role": u.Role, "requestId": requestIDFrom(r)}
	if idn.User != nil {
		fields["operator"] = idn.User.Username
	}
	s.log().Info("audit", "管理员删除账号", fields)
	writeJSON(w, 200, map[string]any{"ok": true})
}
