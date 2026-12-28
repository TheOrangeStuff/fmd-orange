package backend

import (
	"net/http"
	"strings"
	"time"

	"github.com/rs/zerolog/log"
)

// Must be shorter than the idle timeout of common reverse proxies (nginx: 60s)
// and of mobile carrier NATs.
var eventsHeartbeat = 45 * time.Second

const eventsWriteTimeout = 15 * time.Second

// Server-sent events stream that tells the app when to fetch commands and messages.
//
// Only the device that owns the account should connect to this,
// since a connected stream is what marks the device as online.
func getEvents2(w http.ResponseWriter, r *http.Request) {
	user := userFromContext(r)
	token := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
	rc := http.NewResponseController(w)

	// The server-wide timeouts are meant for normal requests and would cut the stream.
	if err := rc.SetReadDeadline(time.Time{}); err != nil {
		log.Error().Err(err).Msg("event stream: cannot clear read deadline")
		http.Error(w, "streaming not supported", http.StatusInternalServerError)
		return
	}

	send := func(s string) bool {
		if rc.SetWriteDeadline(time.Now().Add(eventsWriteTimeout)) != nil {
			return false
		}
		if _, err := w.Write([]byte(s)); err != nil {
			return false
		}
		return rc.Flush() == nil
	}

	// Subscribe before the first event, so that nothing can get lost in between.
	wake, unsubscribe := uio.Events.Subscribe(user.Username)
	defer unsubscribe()

	w.Header().Set(HEADER_CONTENT_TYPE, "text/event-stream")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Accel-Buffering", "no") // disable nginx's response buffering
	w.WriteHeader(http.StatusOK)

	// Always wake once on connect: something may have arrived while the device was offline.
	if !send("event: wake\ndata: {}\n\n") {
		return
	}

	ticker := time.NewTicker(eventsHeartbeat)
	defer ticker.Stop()

	for {
		select {
		case <-r.Context().Done():
			return
		case <-uio.Events.Closed():
			return
		case <-wake:
			if !send("event: wake\ndata: {}\n\n") {
				return
			}
		case <-ticker.C:
			// End the stream once the session was revoked or has expired.
			if _, err := uio.ACC.CheckAccessToken(token); err != nil {
				return
			}
			if !send(": ping\n\n") {
				return
			}
		}
	}
}

type connectionResponse struct {
	Connected bool `json:"connected"`
}

func getConnection2(w http.ResponseWriter, r *http.Request) {
	user := userFromContext(r)
	writeAsJson(w, connectionResponse{uio.Events.IsConnected(user.Username)})
}
