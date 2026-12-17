package main

import (
	"context"
	"net"
	"strings"
	"sync"
	"time"
)

type owner string

func (id owner) valid() bool {
	return len(id) == 64 && strings.Trim(string(id), "0123456789abcdef") == ""
}

type failure string

func (f failure) Error() string { return string(f) }

const (
	invalid      failure = "invalid"
	conflict     failure = "conflict"
	unavailable  failure = "unavailable"
	setupTimeout         = 2 * time.Minute
)

type status struct {
	State string `json:"state"`
	URL   string `json:"url"`
}

type controller interface {
	Status(owner) status
	Connect(owner, string) (status, error)
	Disconnect(owner) (status, error)
}

// The manager serializes registry access. Only the node implementation ever
// sees an enrollment key; a restored node receives an empty key.
type registry interface {
	Enabled() ([]owner, error)
	Add(owner) error
	Forget(owner) error
}

type endpoint struct {
	host     string
	listener net.Listener
	close    func() error
}

type attachNode func(context.Context, owner, string) (endpoint, error)
type serveNode func(context.Context, endpoint)

type enrollment struct {
	status status
	cancel context.CancelFunc
	done   chan struct{}
}

type manager struct {
	mu     sync.Mutex
	nodes  map[owner]*enrollment
	limit  int
	store  registry
	attach attachNode
	serve  serveNode
}

func restore(store registry, limit int, attach attachNode, serve serveNode) (*manager, error) {
	ids, err := store.Enabled()
	if err != nil || len(ids) > limit {
		return nil, unavailable
	}
	m := &manager{store: store, limit: limit, attach: attach, serve: serve, nodes: make(map[owner]*enrollment)}
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, id := range ids {
		m.startLocked(id, "")
	}
	return m, nil
}

func (m *manager) Status(id owner) status {
	m.mu.Lock()
	defer m.mu.Unlock()
	if n := m.nodes[id]; n != nil {
		return n.status
	}
	return status{State: "off"}
}

func (m *manager) Connect(id owner, key string) (status, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.nodes[id] != nil {
		return status{}, conflict
	}
	if len(m.nodes) >= m.limit || m.store.Add(id) != nil {
		return status{}, unavailable
	}
	return m.startLocked(id, key), nil
}

func (m *manager) startLocked(id owner, key string) status {
	ctx, cancel := context.WithCancel(context.Background())
	n := &enrollment{status: status{State: "connecting"}, cancel: cancel, done: make(chan struct{})}
	m.nodes[id] = n
	go m.run(ctx, n, id, key)
	return n.status
}

func (m *manager) publish(n *enrollment, value status) {
	m.mu.Lock()
	n.status = value
	m.mu.Unlock()
}

func (m *manager) run(ctx context.Context, n *enrollment, id owner, key string) {
	defer close(n.done)
	setup, cancel := context.WithTimeout(ctx, setupTimeout)
	// The library's synchronous Start and ListenTLS have no context argument.
	// Publish failure at the deadline, even if cleanup has not returned yet.
	fail := func() { m.publish(n, status{State: "failed"}) }
	stop := context.AfterFunc(setup, fail)
	node, err := m.attach(setup, id, key)
	ready := stop() && err == nil && setup.Err() == nil
	cancel()
	if err == nil {
		defer node.close()
	}
	defer n.cancel()
	if ready {
		m.publish(n, status{State: "online", URL: "https://" + node.host})
		m.serve(ctx, node)
	}
	fail()
}

func (m *manager) Disconnect(id owner) (status, error) {
	m.mu.Lock()
	n := m.nodes[id]
	m.mu.Unlock()
	if n != nil {
		n.cancel()
		<-n.done
		m.mu.Lock()
		defer m.mu.Unlock()
		// Concurrent disconnects can finish after a subsequent reconnect.
		if m.nodes[id] == n {
			if m.store.Forget(id) != nil {
				return status{}, unavailable
			}
			delete(m.nodes, id)
		}
	}
	return status{State: "off"}, nil
}

// Called after the control listener drains. Unlike Disconnect, process
// shutdown must preserve every enrollment for the next process.
func (m *manager) shutdown() {
	for _, n := range m.nodes {
		n.cancel()
	}
	for _, n := range m.nodes {
		<-n.done
	}
}
