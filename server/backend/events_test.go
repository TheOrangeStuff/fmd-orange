package backend

import (
	"bufio"
	"encoding/base64"
	"encoding/json"
	"fmd-server/user"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/spf13/viper"
)

func call(t *testing.T, method, url, token, body string) *http.Response {
	t.Helper()
	req, _ := http.NewRequest(method, url, strings.NewReader(body))
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	return res
}

func body(t *testing.T, res *http.Response) string {
	t.Helper()
	defer res.Body.Close()
	b, err := io.ReadAll(res.Body)
	if err != nil {
		t.Fatal(err)
	}
	return string(b)
}

func waitForLine(t *testing.T, lines <-chan string, want string) {
	t.Helper()
	timeout := time.After(5 * time.Second)
	for {
		select {
		case l, ok := <-lines:
			if !ok {
				t.Fatalf("stream ended while waiting for %q", want)
			}
			if l == want {
				return
			}
		case <-timeout:
			t.Fatalf("timed out waiting for %q", want)
		}
	}
}

func TestEventStream(t *testing.T) {
	eventsHeartbeat = 400 * time.Millisecond
	uio = user.NewUserRepository(t.TempDir(), 100, 5)

	srv := httptest.NewUnstartedServer(buildServeMux(viper.New()))
	// The stream must outlive these
	srv.Config.ReadTimeout = 200 * time.Millisecond
	srv.Config.WriteTimeout = 200 * time.Millisecond
	srv.Start()
	defer srv.Close()
	api := srv.URL + "/api/v2"

	if res := call(t, "GET", api+"/events", "wrong", ""); res.StatusCode != http.StatusUnauthorized {
		t.Fatalf("bad token: got %d", res.StatusCode)
	}

	pw := base64.StdEncoding.EncodeToString([]byte("hash"))
	var reg registerResponse
	res := call(t, "POST", api+"/account/register", "", `{"username":"pixel","salt64":"AAAA","passwordHash64":"`+pw+`","protoVersion":2,"encMasterKey64":"AAAA"}`)
	if err := json.Unmarshal([]byte(body(t, res)), &reg); err != nil {
		t.Fatal(err)
	}
	token := reg.AccessToken

	if got := body(t, call(t, "GET", api+"/account/connection", token, "")); got != `{"connected":false}` {
		t.Errorf("before connecting: %s", got)
	}

	stream := call(t, "GET", api+"/events", token, "")
	defer stream.Body.Close()
	if ct := stream.Header.Get("Content-Type"); ct != "text/event-stream" {
		t.Errorf("content type %s", ct)
	}
	lines := make(chan string, 100)
	go func() {
		s := bufio.NewScanner(stream.Body)
		for s.Scan() {
			lines <- s.Text()
		}
		close(lines)
	}()

	waitForLine(t, lines, "event: wake") // on connect
	waitForLine(t, lines, ": ping")
	waitForLine(t, lines, ": ping") // past the server's write timeout

	if got := body(t, call(t, "GET", api+"/account/connection", token, "")); got != `{"connected":true}` {
		t.Errorf("while connected: %s", got)
	}

	cmd := `{"items":[{"clientItemIdHex":"00112233445566778899aabbccddeeff","unixMillis":5,"ciphertext64":"AAAA"}]}`
	if res := call(t, "POST", api+"/data/command", token, cmd); res.StatusCode != http.StatusOK {
		t.Fatalf("posting command: %d", res.StatusCode)
	}
	waitForLine(t, lines, "event: wake")

	if got := body(t, call(t, "GET", api+"/data/command?since=5", token, "")); got != `{"items":[]}` {
		t.Errorf("since filter: %s", got)
	}
	if res := call(t, "GET", api+"/data/command?limit=x", token, ""); res.StatusCode != http.StatusBadRequest {
		t.Errorf("bad limit: %d", res.StatusCode)
	}

	// Revoking the session ends the stream
	call(t, "POST", api+"/account/logout", token, "")
	timeout := time.After(5 * time.Second)
	for {
		select {
		case _, ok := <-lines:
			if !ok {
				return
			}
		case <-timeout:
			t.Fatal("stream still open after logout")
		}
	}
}
