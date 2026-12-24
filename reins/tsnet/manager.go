package main

import (
	"context"
	"errors"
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

// Why an enrollment failed. The words are part of the control protocol.
type reason string

const (
	unreachable     reason = "unreachable"      // no connection to the coordination server before the deadline
	refused         reason = "refused"          // the coordination server answered with an error; see Detail
	approvalPending reason = "approval-pending" // the tailnet had not approved the device at the deadline
	magicDNSOff     reason = "magicdns-off"
	httpsOff        reason = "https-off"    // the tailnet issues no certificate for this node's name
	nodeInvalid     reason = "node-invalid" // a restored node has nothing to sign in with, or may not sign in
	timedOut        reason = "timeout"
	internal        reason = "internal" // the node could not start, or stopped serving
)

type status struct {
	State  string `json:"state"`
	URL    string `json:"url"`
	Reason reason `json:"reason,omitzero"`
	Detail string `json:"detail,omitzero"` // with refused: the coordination server's words
}

// Why a node is not serving. The cause is for the gateway log only.
type setupError struct {
	reason reason
	detail string
	cause  error
}

func (e *setupError) Error() string {
	if e.cause == nil {
		return string(e.reason)
	}
	return string(e.reason) + ": " + clean(e.cause.Error())
}

func explain(err error) *setupError {
	var known *setupError
	switch {
	case errors.As(err, &known):
		return known
	case err == nil, errors.Is(err, context.DeadlineExceeded): // nil: the node came up too late
		return &setupError{reason: timedOut}
	}
	return &setupError{reason: internal, cause: err}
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
	logf   func(string, ...any) // one line for each change of an enrollment; never a key
}

func restore(store registry, limit int, attach attachNode, serve serveNode, logf func(string, ...any)) (*manager, error) {
	ids, err := store.Enabled()
	if err != nil || len(ids) > limit {
		return nil, unavailable
	}
	m := &manager{store: store, limit: limit, attach: attach, serve: serve, logf: logf, nodes: make(map[owner]*enrollment)}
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

// A node stopped on request is not explained: Disconnect forgets it and
// shutdown keeps it for the next process.
func (m *manager) fail(ctx context.Context, n *enrollment, id owner, why *setupError) {
	if ctx.Err() != nil {
		m.publish(n, status{State: "failed", Reason: internal})
		return
	}
	m.publish(n, status{State: "failed", Reason: why.reason, Detail: why.detail})
	m.logf("node %s: failed: %s", id, why)
}

func (m *manager) run(ctx context.Context, n *enrollment, id owner, key string) {
	defer close(n.done)
	setup, cancel := context.WithTimeout(ctx, setupTimeout)
	// The library's synchronous Start and ListenTLS have no context argument.
	// Publish failure at the deadline, even if cleanup has not returned yet.
	stop := context.AfterFunc(setup, func() { m.fail(ctx, n, id, &setupError{reason: timedOut}) })
	if key == "" {
		m.logf("node %s: connecting from saved state", id)
	} else {
		m.logf("node %s: connecting with a new key", id)
	}
	node, err := m.attach(setup, id, key)
	pending := stop() // false: the deadline has published the failure, which stays
	ready := pending && err == nil && setup.Err() == nil
	cancel()
	if err == nil {
		defer node.close()
	}
	defer n.cancel()
	if ready {
		m.publish(n, status{State: "online", URL: "https://" + node.host})
		m.logf("node %s: online", id)
		m.serve(ctx, node)
		err = &setupError{reason: internal, cause: errors.New("the tailnet listener stopped")}
	}
	if pending {
		m.fail(ctx, n, id, explain(err))
	} else if ctx.Err() == nil {
		m.logf("node %s: setup ended after its deadline: %s", id, explain(err))
	}
}

func (m *manager) Disconnect(id owner) (status, error) {
	m.mu.Lock()
	n := m.nodes[id]
	m.mu.Unlock()
	if n != nil {
		n.cancel()
		<-n.done
		if err := m.forget(id, n); err != nil {
			m.logf("node %s: could not be removed: %s", id, clean(err.Error()))
			return status{}, unavailable
		}
	}
	return status{State: "off"}, nil
}

func (m *manager) forget(id owner, n *enrollment) error {
	m.mu.Lock()
	// Concurrent disconnects can finish after a subsequent reconnect.
	current := m.nodes[id] == n
	var err error
	if current {
		if err = m.store.Forget(id); err == nil {
			delete(m.nodes, id)
		}
	}
	m.mu.Unlock()
	if current && err == nil {
		m.logf("node %s: removed", id)
	}
	return err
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
