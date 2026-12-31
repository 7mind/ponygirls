package main

import (
	"context"
	"errors"
	"fmt"
	"reflect"
	"slices"
	"strings"
	"sync"
	"testing"
	"testing/synctest"
	"time"

	"tailscale.com/ipn"
)

func testOwner(letter string) owner { return owner(strings.Repeat(letter, 64)) }

func registryContract(t *testing.T, r registry) {
	a, b := testOwner("a"), testOwner("b")
	if r.Add(a) != nil || r.Add(b) != nil || r.Add(a) == nil {
		t.Fatal("must not reuse an existing enrollment")
	}
	if r.Forget(a) != nil || r.Forget(a) != nil {
		t.Fatal("forget must be idempotent")
	}
	if ids, err := r.Enabled(); err != nil || !slices.Equal(ids, []owner{b}) {
		t.Fatalf("remaining owners: %v, %v", ids, err)
	}
}

func waitForCancel(ctx context.Context, _ endpoint) { <-ctx.Done() }
func quiet(string, ...any)                          {}
func reachable(context.Context) error               { return nil }

func lifecycleContract(t *testing.T, r registry) {
	synctest.Test(t, func(t *testing.T) {
		a, b, c := testOwner("a"), testOwner("b"), testOwner("c")
		attach := func(ctx context.Context, id owner, key string) (endpoint, error) {
			if key != "synthetic-"+string(id) {
				return endpoint{}, errors.New("wrong enrollment key")
			}
			return dummyNode(ctx, id, key)
		}
		m, err := restore(r, 2, attach, waitForCancel, quiet)
		if err != nil {
			t.Fatal(err)
		}
		for _, id := range []owner{a, b} {
			if v, err := m.Connect(id, "synthetic-"+string(id)); err != nil || v != (status{State: "connecting"}) {
				t.Fatalf("connect: %v, %v", v, err)
			}
		}
		synctest.Wait()
		if m.Status(a).State != "online" || m.Status(b).State != "online" || m.Status(a).URL == m.Status(b).URL {
			t.Fatalf("distinct endpoints: %v, %v", m.Status(a), m.Status(b))
		}
		if _, err := m.Connect(a, "another"); err != conflict {
			t.Fatalf("duplicate at capacity: %v", err)
		}
		if _, err := m.Connect(c, "another"); err != unavailable || m.Status(c).State != "off" {
			t.Fatalf("capacity refusal: %v, %v", err, m.Status(c))
		}
		for range 2 {
			if v, err := m.Disconnect(a); err != nil || v != (status{State: "off"}) {
				t.Fatalf("disconnect: %v, %v", v, err)
			}
		}
		before := m.Status(b)
		m.shutdown()
		restored, err := restore(r, 2, func(ctx context.Context, id owner, key string) (endpoint, error) {
			if key != "" {
				return endpoint{}, errors.New("key replayed on restart")
			}
			return dummyNode(ctx, id, key)
		}, waitForCancel, quiet)
		if err != nil {
			t.Fatal(err)
		}
		defer restored.shutdown()
		synctest.Wait()
		if before.State != "online" || restored.Status(b) != before || restored.Status(a).State != "off" {
			t.Fatalf("restart: %v, %v", restored.Status(a), restored.Status(b))
		}
	})
}

func TestMemoryRegistry(t *testing.T)  { registryContract(t, make(memoryRegistry)) }
func TestMemoryLifecycle(t *testing.T) { lifecycleContract(t, make(memoryRegistry)) }

func TestRestoreLimit(t *testing.T) {
	r := memoryRegistry{testOwner("a"): {}, testOwner("b"): {}}
	if m, err := restore(r, 1, dummyNode, waitForCancel, quiet); err != unavailable {
		if m != nil {
			m.shutdown()
		}
		t.Fatalf("expected a startup refusal, got %v", err)
	}
}

func TestListenerFailure(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		s := newDummyServer(testNode)
		g, err := newGateway(testTarget, "https://"+publicAuthority, localBackend{})
		if err != nil {
			t.Fatal(err)
		}
		var log recorder
		m, err := restore(make(memoryRegistry), 1, func(ctx context.Context, _ owner, _ string) (endpoint, error) {
			return listenTailnet(ctx, s, false, reachable)
		}, g.serve, log.logf)
		if err != nil {
			t.Fatal(err)
		}
		defer m.shutdown()
		id := testOwner("d")
		if _, err := m.Connect(id, "synthetic"); err != nil {
			t.Fatal(err)
		}
		synctest.Wait()
		if m.Status(id).State != "online" || log.count(string(id)+": online") != 1 {
			t.Fatalf("listener never came up: %v, log %q", m.Status(id), log.lines)
		}
		s.listener.Close()
		synctest.Wait()
		if m.Status(id) != (status{State: "failed", Reason: internal}) || log.count(string(id)+": failed: internal: ") != 1 {
			t.Fatalf("stale endpoint after listener failure: %v, log %q", m.Status(id), log.lines)
		}
		// The log may leave the service; the tailnet's name must not leave with it.
		if log.count(testNode) != 0 || log.count("tenant") != 0 {
			t.Fatalf("log names the tailnet: %q", log.lines)
		}
	})
}

func TestLateSetupNeverGoesOnline(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		id := testOwner("e")
		release := make(chan struct{})
		m, err := restore(make(memoryRegistry), 1, func(ctx context.Context, id owner, key string) (endpoint, error) {
			<-release
			return dummyNode(ctx, id, key)
		}, func(context.Context, endpoint) { t.Error("late listener served requests") }, quiet)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := m.Connect(id, "first"); err != nil {
			t.Fatal(err)
		}
		synctest.Wait()
		time.Sleep(setupTimeout)
		synctest.Wait()
		if got := m.Status(id); got != (status{State: "failed", Reason: timedOut}) {
			t.Errorf("setup still reported %v after its deadline", got)
		}
		close(release)
		synctest.Wait()
		m.shutdown()
	})
}

func TestPendingEnrollment(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		id := testOwner("f")
		m, err := restore(make(memoryRegistry), 1, func(ctx context.Context, _ owner, _ string) (endpoint, error) {
			<-ctx.Done()
			return endpoint{}, ctx.Err()
		}, waitForCancel, quiet)
		if err != nil {
			t.Fatal(err)
		}
		defer m.shutdown()
		start := time.Now()
		if _, err := m.Connect(id, "first"); err != nil {
			t.Fatal(err)
		}
		if _, err := m.Connect(id, "second"); err != conflict {
			t.Fatalf("duplicate during setup: %v", err)
		}
		if v, err := m.Disconnect(id); err != nil || v.State != "off" || !start.Equal(time.Now()) {
			t.Fatalf("pending disconnect waited for setup: %v, %v", v, err)
		}
		if _, err := m.Connect(id, "third"); err != nil {
			t.Fatal(err)
		}
		synctest.Wait()
		time.Sleep(2*time.Minute - time.Nanosecond)
		if m.Status(id).State != "connecting" {
			t.Fatal("setup stopped early or connect blocked")
		}
		time.Sleep(time.Nanosecond)
		synctest.Wait()
		if m.Status(id) != (status{State: "failed", Reason: timedOut}) {
			t.Fatal("setup did not fail at its deadline")
		}
		if _, err := m.Connect(id, "fourth"); err != conflict {
			t.Fatalf("failed enrollment was overwritten: %v", err)
		}
	})
}

type recorder struct {
	mu    sync.Mutex
	lines []string
}

func (r *recorder) logf(format string, args ...any) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.lines = append(r.lines, fmt.Sprintf(format, args...))
}

func (r *recorder) count(part string) int {
	r.mu.Lock()
	defer r.mu.Unlock()
	n := 0
	for _, line := range r.lines {
		if strings.Contains(line, part) {
			n++
		}
	}
	return n
}

func TestUnreachableControlIsReportedBeforeTheDeadline(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		const key = "tskey-auth-synthetic_A1"
		id := testOwner("a")
		var log recorder
		m, err := restore(make(memoryRegistry), 1, func(ctx context.Context, _ owner, key string) (endpoint, error) {
			return listenTailnet(ctx, waitingServer{newDummyServer(testNode), ipn.NeedsLogin}, key == "", func(context.Context) error {
				return errors.New("dial tcp 192.0.2.1:443: i/o timeout")
			})
		}, waitForCancel, log.logf)
		if err != nil {
			t.Fatal(err)
		}
		defer m.shutdown()
		ask := func(operation wireNetworkRequest) wireGatewayReply {
			return exchange(t, memoryDial(m), message(id, operation))
		}
		if reply := ask(wireNetworkRequestConnect{key}); reply != (wireGatewayReplyStatus{State: wireNetworkStateConnecting}) {
			t.Fatalf("connect: %+v", reply)
		}
		time.Sleep(setupTimeout - diagnosisReserve - time.Nanosecond)
		synctest.Wait()
		if reply := ask(wireNetworkRequestStatus{}); reply != (wireGatewayReplyStatus{State: wireNetworkStateConnecting}) {
			t.Fatalf("gave up early: %+v", reply)
		}
		time.Sleep(time.Nanosecond)
		synctest.Wait()
		failed := wireGatewayReplyStatus{State: wireNetworkStateFailed, Reason: new("unreachable")}
		if reply := ask(wireNetworkRequestStatus{}); !reflect.DeepEqual(reply, failed) {
			t.Fatalf("at the end of the wait: %+v", reply)
		}
		// The deadline itself must neither replace the explanation nor repeat it.
		time.Sleep(diagnosisReserve)
		synctest.Wait()
		if reply := ask(wireNetworkRequestStatus{}); !reflect.DeepEqual(reply, failed) || log.count("failed") != 1 || log.count(string(id)+": failed: unreachable: dial tcp 192.0.2.1:443: i/o timeout") != 1 {
			t.Fatalf("after the deadline: %+v, log %q", reply, log.lines)
		}
		if reply := ask(wireNetworkRequestDisconnect{}); reply != (wireGatewayReplyStatus{State: wireNetworkStateOff}) || log.count(string(id)+": removed") != 1 {
			t.Fatalf("disconnect: %+v, log %q", reply, log.lines)
		}
		if log.count("synthetic_A1") != 0 || log.count(string(id)+": connecting with a new key") != 1 {
			t.Fatalf("log %q", log.lines)
		}
	})
}

func TestRefusalReachesTheOwner(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		id := testOwner("b")
		m, err := restore(make(memoryRegistry), 1, func(ctx context.Context, _ owner, _ string) (endpoint, error) {
			return listenTailnet(ctx, failingServer{newDummyServer(testNode), refusal{"invalid key: API key does not exist"}}, false, reachable)
		}, waitForCancel, quiet)
		if err != nil {
			t.Fatal(err)
		}
		defer m.shutdown()
		if _, err := m.Connect(id, "synthetic"); err != nil {
			t.Fatal(err)
		}
		synctest.Wait()
		reply := exchange(t, memoryDial(m), message(id, wireNetworkRequestStatus{}))
		if !reflect.DeepEqual(reply, wireGatewayReplyStatus{State: wireNetworkStateFailed, Reason: new("refused"), Detail: new("invalid key: API key does not exist")}) {
			t.Fatalf("status of a refused enrollment: %+v", reply)
		}
	})
}

func TestDeadlineVerdictStays(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		id := testOwner("d")
		release := make(chan struct{})
		var log recorder
		m, err := restore(make(memoryRegistry), 1, func(context.Context, owner, string) (endpoint, error) {
			<-release
			return endpoint{}, &setupError{reason: refused, detail: "too late to matter"}
		}, waitForCancel, log.logf)
		if err != nil {
			t.Fatal(err)
		}
		defer m.shutdown()
		if _, err := m.Connect(id, "synthetic"); err != nil {
			t.Fatal(err)
		}
		time.Sleep(setupTimeout)
		synctest.Wait()
		close(release)
		synctest.Wait()
		// A browser stops asking once it has seen the failure, so it must not change.
		if got := m.Status(id); got != (status{State: "failed", Reason: timedOut}) || log.count(": failed: ") != 1 || log.count("after its deadline: refused") != 1 {
			t.Fatalf("status %v, log %q", got, log.lines)
		}
	})
}

type stuckRegistry struct{ memoryRegistry }

func (stuckRegistry) Forget(owner) error { return errors.New("directory is busy") }

func TestFailedRemovalKeepsTheEnrollment(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		id := testOwner("e")
		var log recorder
		m, err := restore(stuckRegistry{make(memoryRegistry)}, 1, dummyNode, waitForCancel, log.logf)
		if err != nil {
			t.Fatal(err)
		}
		defer m.shutdown()
		if _, err := m.Connect(id, "synthetic"); err != nil {
			t.Fatal(err)
		}
		synctest.Wait()
		if _, err := m.Disconnect(id); err != unavailable {
			t.Fatalf("disconnect: %v", err)
		}
		// Its node is stopped, so it must not look online, and it still occupies its place.
		if got := m.Status(id); got != (status{State: "failed", Reason: internal}) || log.count(string(id)+": could not be removed") != 1 {
			t.Fatalf("status %v, log %q", got, log.lines)
		}
		if _, err := m.Connect(id, "another"); err != conflict {
			t.Fatalf("a stuck enrollment was overwritten: %v", err)
		}
	})
}

func TestRequestedStopIsNotLoggedAsFailure(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		id := testOwner("c")
		var log recorder
		m, err := restore(make(memoryRegistry), 1, func(ctx context.Context, _ owner, key string) (endpoint, error) {
			return listenTailnet(ctx, waitingServer{newDummyServer(testNode), ipn.NeedsLogin}, key == "", func(context.Context) error {
				return errors.New("no route")
			})
		}, waitForCancel, log.logf)
		if err != nil {
			t.Fatal(err)
		}
		defer m.shutdown()
		if _, err := m.Connect(id, "synthetic"); err != nil {
			t.Fatal(err)
		}
		synctest.Wait()
		if v, err := m.Disconnect(id); err != nil || v != (status{State: "off"}) {
			t.Fatalf("disconnect: %v, %v", v, err)
		}
		synctest.Wait() // the deadline's own goroutine may still be about to report
		if log.count("failed") != 0 || log.count("removed") != 1 {
			t.Fatalf("log %q", log.lines)
		}
	})
}
