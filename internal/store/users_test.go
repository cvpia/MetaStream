package store

import (
	"testing"
	"time"
)

func TestAdminNeverExpiresAndNonAdminRequiresExpiry(t *testing.T) {
	st, err := Open(t.TempDir() + "/config.json")
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()

	past := time.Now().Add(-time.Hour)
	admin := &User{Username: "root", Role: RoleAdmin, ExpireAt: past}
	if err := st.CreateUser(admin); err != nil {
		t.Fatal(err)
	}
	if !admin.ExpireAt.IsZero() {
		t.Fatalf("admin expiry should be cleared on create, got %v", admin.ExpireAt)
	}
	loaded, err := st.GetUser(admin.ID)
	if err != nil || loaded == nil {
		t.Fatalf("load admin: %v", err)
	}
	if loaded.Expired(time.Now()) {
		t.Fatalf("admin must never expire")
	}
	// even an in-memory admin with a past expiry is never expired
	legacy := &User{Role: RoleAdmin, ExpireAt: past}
	if legacy.Expired(time.Now()) {
		t.Fatalf("legacy admin with past expiry must still be active")
	}

	member := &User{Username: "mem", Role: RoleMember}
	if err := st.CreateUser(member); err != nil {
		t.Fatal(err)
	}
	if member.ExpireAt.IsZero() {
		t.Fatalf("member without explicit expiry should get the default TTL")
	}
	if (&User{Role: RoleMember, ExpireAt: past}).Expired(time.Now()) == false {
		t.Fatalf("expired member must be rejected")
	}

	if n, err := st.CountActiveAdmins(time.Now()); err != nil || n != 1 {
		t.Fatalf("active admins = %d, err=%v; want 1", n, err)
	}
}
