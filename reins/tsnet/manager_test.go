package main

import (
	"context"
	"errors"
	"slices"
	"strings"
	"testing"
	"testing/synctest"
	"time"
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

func lifecycleContract(t *testing.T, r registry) {
	synctest.Test(t, func(t *testing.T) {
		a, b, c := testOwner("a"), testOwner("b"), testOwner("c")
		attach := func(ctx context.Context, id owner, key string) (endpoint, error) {
			if key != "synthetic-"+string(id) {
				return endpoint{}, errors.New("wrong enrollment key")
			}
			return dummyNode(ctx, id, key)
		}
		m, err := restore(r, 2, attach, waitForCancel)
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
		}, waitForCancel)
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
	if m, err := restore(r, 1, dummyNode, waitForCancel); err != unavailable {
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
		m, err := restore(make(memoryRegistry), 1, func(ctx context.Context, _ owner, _ string) (endpoint, error) {
			return listenTailnet(ctx, s)
		}, g.serve)
		if err != nil {
			t.Fatal(err)
		}
		defer m.shutdown()
		id := testOwner("d")
		if _, err := m.Connect(id, "synthetic"); err != nil {
			t.Fatal(err)
		}
		synctest.Wait()
		if m.Status(id).State != "online" {
			t.Fatal("listener never came up")
		}
		s.listener.Close()
		synctest.Wait()
		if m.Status(id) != (status{State: "failed"}) {
			t.Fatal("stale endpoint after listener failure")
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
		}, func(context.Context, endpoint) { t.Error("late listener served requests") })
		if err != nil {
			t.Fatal(err)
		}
		if _, err := m.Connect(id, "first"); err != nil {
			t.Fatal(err)
		}
		synctest.Wait()
		time.Sleep(setupTimeout)
		synctest.Wait()
		if got := m.Status(id); got != (status{State: "failed"}) {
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
		}, waitForCancel)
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
		if m.Status(id) != (status{State: "failed"}) {
			t.Fatal("setup did not fail at its deadline")
		}
		if _, err := m.Connect(id, "fourth"); err != conflict {
			t.Fatalf("failed enrollment was overwritten: %v", err)
		}
	})
}
