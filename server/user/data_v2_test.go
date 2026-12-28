package user

import (
	"fmd-server/constants"
	"fmt"
	"testing"
	"time"
)

func newTestUser(t *testing.T, name string, repo *UserRepository) *FMDUser {
	t.Helper()
	if _, err := repo.CreateNewUser(constants.CryptoProtoV2, "encKey", "", "", "", pwHash, name); err != nil {
		t.Fatal(err)
	}
	u, err := repo.UB.GetByName(name)
	if err != nil {
		t.Fatal(err)
	}
	return u
}

func addItem(t *testing.T, repo *UserRepository, u *FMDUser, typ string, id int, millis uint64) {
	t.Helper()
	item := EncryptedItemDtoV2{ClientItemIdHex: fmt.Sprintf("%032x", id), UnixMillis: millis, CiphertextBase64: "AA=="}
	if err := repo.AddDataV2(u, typ, []EncryptedItemDtoV2{item}); err != nil {
		t.Fatal(err)
	}
}

func millisOf(t *testing.T, repo *UserRepository, u *FMDUser, typ string, since uint64, limit int) []uint64 {
	t.Helper()
	items, err := repo.GetDataV2(u, typ, since, limit)
	if err != nil {
		t.Fatal(err)
	}
	out := []uint64{}
	for _, it := range items {
		out = append(out, it.UnixMillis)
	}
	return out
}

func TestSinceAndLimit(t *testing.T) {
	repo := NewUserRepository(t.TempDir(), 100, 5)
	u := newTestUser(t, alice, &repo)
	for i := 1; i <= 5; i++ {
		addItem(t, &repo, u, "status", i, uint64(i*10))
	}
	for _, tc := range []struct {
		since uint64
		limit int
		want  string
	}{{0, 0, "[10 20 30 40 50]"}, {20, 0, "[30 40 50]"}, {0, 2, "[40 50]"}, {30, 1, "[50]"}, {50, 0, "[]"}} {
		if got := fmt.Sprint(millisOf(t, &repo, u, "status", tc.since, tc.limit)); got != tc.want {
			t.Errorf("since=%d limit=%d: got %s, want %s", tc.since, tc.limit, got, tc.want)
		}
	}
}

func TestNewestIsNotTheLastToArrive(t *testing.T) {
	repo := NewUserRepository(t.TempDir(), 100, 5)
	u := newTestUser(t, alice, &repo)
	for i, millis := range []uint64{10, 30, 20} {
		addItem(t, &repo, u, "location", i, millis)
	}
	if got := fmt.Sprint(millisOf(t, &repo, u, "location", 0, 1)); got != "[30]" {
		t.Errorf("newest: got %s", got)
	}
	if got := fmt.Sprint(millisOf(t, &repo, u, "location", 0, 0)); got != "[10 20 30]" {
		t.Errorf("all: got %s", got)
	}
}

func TestPruneIsScopedToUserAndType(t *testing.T) {
	repo := NewUserRepository(t.TempDir(), 3, 5)
	a := newTestUser(t, alice, &repo)
	b := newTestUser(t, "bob", &repo)
	addItem(t, &repo, b, "location", 100, 1)
	addItem(t, &repo, a, "status", 101, 1)
	for i := 1; i <= 6; i++ {
		addItem(t, &repo, a, "location", i, uint64(i))
	}
	if got := fmt.Sprint(millisOf(t, &repo, a, "location", 0, 0)); got != "[4 5 6]" {
		t.Errorf("alice locations: %s", got)
	}
	if n := len(millisOf(t, &repo, a, "status", 0, 0)); n != 1 {
		t.Errorf("alice status count %d", n)
	}
	if n := len(millisOf(t, &repo, b, "location", 0, 0)); n != 1 {
		t.Errorf("bob location count %d", n)
	}
}

func TestRetention(t *testing.T) {
	repo := NewUserRepository(t.TempDir(), 100, 5)
	repo.RetentionDays = 365
	u := newTestUser(t, alice, &repo)
	old := uint64(time.Now().AddDate(0, 0, -366).UnixMilli())
	recent := uint64(time.Now().AddDate(0, 0, -364).UnixMilli())
	addItem(t, &repo, u, "location", 1, old)
	addItem(t, &repo, u, "location", 2, recent)
	if got := millisOf(t, &repo, u, "location", 0, 0); len(got) != 1 || got[0] != recent {
		t.Errorf("got %v, want only %d", got, recent)
	}
}

func TestEventHub(t *testing.T) {
	h := NewEventHub()
	if h.Notify(alice) {
		t.Error("nobody should be connected")
	}
	ch, cancel := h.Subscribe(alice)
	other, cancelOther := h.Subscribe("bob")
	defer cancelOther()
	h.Notify(alice)
	h.Notify(alice) // merged, must not block
	<-ch
	select {
	case <-other:
		t.Error("bob must not be woken for alice")
	default:
	}
	cancel()
	if h.IsConnected(alice) {
		t.Error("still connected after unsubscribe")
	}
}
