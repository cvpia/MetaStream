package store

import "testing"

func TestRequestsLifecycle(t *testing.T) {
	st := openTestStore(t)
	r := &MediaRequest{UserID: "u1", Username: "alice", Title: "某电影", MediaType: "movie", Year: 2026}
	if err := st.CreateRequest(r); err != nil || r.ID == 0 || r.Status != "pending" {
		t.Fatalf("create: %+v err=%v", r, err)
	}
	list, err := st.ListRequests(10)
	if err != nil || len(list) != 1 || list[0].Title != "某电影" {
		t.Fatalf("list: %+v err=%v", list, err)
	}
	r.Status, r.Message = "done", "已入库"
	if err := st.UpdateRequest(r); err != nil {
		t.Fatal(err)
	}
	list, _ = st.ListRequests(10)
	if list[0].Status != "done" || list[0].Message != "已入库" {
		t.Fatalf("after update: %+v", list[0])
	}
	if err := st.DeleteRequest(r.ID); err != nil {
		t.Fatal(err)
	}
	if l, _ := st.ListRequests(10); len(l) != 0 {
		t.Fatalf("not deleted: %+v", l)
	}
}

func TestSubscriptionsLifecycle(t *testing.T) {
	st := openTestStore(t)
	s1 := &Subscription{UserID: "u1", Title: "某剧", MediaType: "tv", Year: 2026, TMDBID: 123}
	s2 := &Subscription{UserID: "u2", Title: "某片", MediaType: "movie"}
	if err := st.CreateSubscription(s1); err != nil || s1.ID == 0 || s1.Status != "active" {
		t.Fatalf("create tv: %+v err=%v", s1, err)
	}
	if err := st.CreateSubscription(s2); err != nil {
		t.Fatal(err)
	}
	list, err := st.ListSubscriptions()
	if err != nil || len(list) != 2 {
		t.Fatalf("list: %+v err=%v", list, err)
	}
	s1.Status, s1.Attempts, s1.Message, s1.TMDBID = "done", 2, "已完结", 123
	if err := st.UpdateSubscription(s1); err != nil {
		t.Fatal(err)
	}
	list, _ = st.ListSubscriptions()
	// active subscription sorts before done ones
	if list[0].Title != "某片" || list[1].Status != "done" || list[1].Attempts != 2 || list[1].Message != "已完结" {
		t.Fatalf("after update: %+v", list)
	}
	if err := st.DeleteSubscription(s2.ID); err != nil {
		t.Fatal(err)
	}
	if l, _ := st.ListSubscriptions(); len(l) != 1 {
		t.Fatalf("not deleted: %+v", l)
	}
}
