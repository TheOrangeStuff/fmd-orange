package user

import "sync"

// EventHub wakes up connected clients (long-lived GET /api/v2/events streams)
// when there is something for them to fetch. It never carries any payload:
// clients fetch and decrypt the actual command themselves.
type EventHub struct {
	mu     sync.Mutex
	subs   map[string]map[chan struct{}]struct{} // username -> subscribers
	closed chan struct{}
	once   sync.Once
}

func NewEventHub() *EventHub {
	return &EventHub{
		subs:   make(map[string]map[chan struct{}]struct{}),
		closed: make(chan struct{}),
	}
}

// Subscribe returns a wake-up channel and a function to unsubscribe.
// The channel has a buffer of one: wake-ups that arrive while one is pending are merged.
func (h *EventHub) Subscribe(username string) (<-chan struct{}, func()) {
	ch := make(chan struct{}, 1)

	h.mu.Lock()
	defer h.mu.Unlock()
	if h.subs[username] == nil {
		h.subs[username] = make(map[chan struct{}]struct{})
	}
	h.subs[username][ch] = struct{}{}

	return ch, func() {
		h.mu.Lock()
		defer h.mu.Unlock()
		delete(h.subs[username], ch)
		if len(h.subs[username]) == 0 {
			delete(h.subs, username)
		}
	}
}

// Notify wakes all subscribers of the user. Returns whether there were any.
func (h *EventHub) Notify(username string) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	for ch := range h.subs[username] {
		select {
		case ch <- struct{}{}:
		default: // a wake-up is already pending
		}
	}
	return len(h.subs[username]) > 0
}

func (h *EventHub) IsConnected(username string) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	return len(h.subs[username]) > 0
}

// Close ends all streams, so that they don't hold up the server shutdown.
func (h *EventHub) Close() {
	h.once.Do(func() { close(h.closed) })
}

func (h *EventHub) Closed() <-chan struct{} {
	return h.closed
}
