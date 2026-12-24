package main

import (
	"context"
	"errors"
	"net"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"testing/synctest"
	"time"

	"tailscale.com/ipn"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/tsnet"
	"tailscale.com/types/logger"
)

func reasonOf(err error) reason {
	var known *setupError
	if errors.As(err, &known) {
		return known.reason
	}
	return ""
}

func TestTailnetNeedsSelfHTTPS(t *testing.T) {
	for _, c := range []struct {
		alter func(dummyServer)
		want  reason
	}{
		{func(s dummyServer) { s.status.CurrentTailnet.MagicDNSEnabled = false }, magicDNSOff},
		{func(s dummyServer) { s.status.CurrentTailnet = nil }, internal},
		{func(s dummyServer) { s.status.CertDomains = nil }, httpsOff},
		{func(s dummyServer) { s.status.Self.DNSName = "another.tenant.ts.net." }, httpsOff},
		{func(s dummyServer) { s.status.Self = nil }, internal},
	} {
		s := newDummyServer(testNode)
		c.alter(s)
		if _, err := listenTailnet(t.Context(), s, false, reachable); reasonOf(err) != c.want {
			t.Fatalf("node without own HTTPS name: got %v, want %s for %v", err, c.want, s.status)
		}
	}
	s := newDummyServer(testNode)
	s.status.CertDomains = append([]string{"other.tenant.ts.net"}, testNode)
	n, err := listenTailnet(t.Context(), s, false, reachable)
	if err != nil || n.host != testNode {
		t.Fatalf("did not select this node's DNS name: %v, %v", n, err)
	}
	n.close()
}

// A node that never comes up. Like the real one it reports where it stood
// when its wait ended.
type waitingServer struct {
	dummyServer
	state ipn.State
}

func (s waitingServer) Up(ctx context.Context) (*ipnstate.Status, error) {
	<-ctx.Done()
	return nil, stalled{s.state}
}

func TestStalledSetupIsExplained(t *testing.T) {
	blocked := errors.New("no route")
	for _, c := range []struct {
		state  ipn.State
		saved  bool
		probe  error
		want   reason
		probed bool
	}{
		{ipn.NeedsLogin, false, blocked, unreachable, true},
		{ipn.NoState, true, blocked, unreachable, true},
		{ipn.NeedsLogin, false, nil, timedOut, true},
		{ipn.NeedsLogin, true, nil, nodeInvalid, true},
		{ipn.NoState, true, nil, timedOut, true},
		{ipn.NeedsMachineAuth, false, blocked, approvalPending, false},
		{ipn.Starting, false, blocked, timedOut, false},
	} {
		synctest.Test(t, func(t *testing.T) {
			ctx, cancel := context.WithTimeout(t.Context(), setupTimeout)
			defer cancel()
			start, probed := time.Now(), false
			_, err := listenTailnet(ctx, waitingServer{newDummyServer(testNode), c.state}, c.saved, func(context.Context) error {
				probed = true
				return c.probe
			})
			if reasonOf(err) != c.want || probed != c.probed {
				t.Errorf("%v, saved=%t, probe=%v: got %v (probed=%t), want %s (probed=%t)", c.state, c.saved, c.probe, err, probed, c.want, c.probed)
			}
			// The explanation must exist before the enrollment is published as failed.
			if waited := time.Since(start); waited != setupTimeout-diagnosisReserve {
				t.Errorf("%v: explained after %v, want %v", c.state, waited, setupTimeout-diagnosisReserve)
			}
		})
	}
}

func TestRequestedStopIsNotProbed(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		ctx, cancel := context.WithTimeout(t.Context(), setupTimeout)
		go func() {
			time.Sleep(time.Second)
			cancel()
		}()
		start := time.Now()
		_, err := listenTailnet(ctx, waitingServer{newDummyServer(testNode), ipn.NeedsLogin}, false, func(context.Context) error {
			t.Error("probed for a node that was stopped on request")
			return nil
		})
		if err == nil || time.Since(start) != time.Second {
			t.Fatalf("stop was not immediate: %v after %v", err, time.Since(start))
		}
	})
}

// A node whose wait outlives the time kept back for the explanation.
type deafServer struct {
	dummyServer
	until context.Context
}

func (s deafServer) Up(context.Context) (*ipnstate.Status, error) {
	<-s.until.Done()
	return nil, stalled{ipn.NeedsLogin}
}

func TestLateWaitIsNotBlamedOnTheNetwork(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		ctx, cancel := context.WithTimeout(t.Context(), setupTimeout)
		defer cancel()
		_, err := listenTailnet(ctx, deafServer{newDummyServer(testNode), ctx}, false, func(ctx context.Context) error {
			t.Error("probed with no time left: every such probe fails")
			return ctx.Err()
		})
		if reasonOf(err) != timedOut {
			t.Fatalf("got %v", err)
		}
	})
}

type failingServer struct {
	dummyServer
	err error
}

func (s failingServer) Up(context.Context) (*ipnstate.Status, error) { return nil, s.err }

func TestImmediateFailureIsExplained(t *testing.T) {
	unprobed := func(context.Context) error {
		t.Error("probed although the node had answered")
		return nil
	}
	ctx, cancel := context.WithTimeout(t.Context(), setupTimeout)
	defer cancel()
	const key = "tskey-auth-kSYNTHETIC11CNTRL-abcdefghijklmnop_-"
	said := "invalid key: " + key + " is not\x1b[31m valid " + strings.Repeat("x", 2*maxDetail)
	_, err := listenTailnet(ctx, failingServer{newDummyServer(testNode), refusal{said}}, false, unprobed)
	var known *setupError
	if !errors.As(err, &known) || known.reason != refused {
		t.Fatalf("refusal: %v", err)
	}
	if !strings.HasPrefix(known.detail, "invalid key: tskey-[redacted] is not?[31m valid xxx") || len(known.detail) != maxDetail {
		t.Errorf("the coordination server's words were not bounded for display: %q", known.detail)
	}
	if strings.Contains(known.detail+err.Error(), "SYNTHETIC") {
		t.Errorf("a key reached the reply or the log: %q, %q", known.detail, err)
	}
	if _, err := listenTailnet(ctx, failingServer{newDummyServer(testNode), errors.New("disk full")}, false, unprobed); reasonOf(err) != internal {
		t.Errorf("local failure before the deadline: %v", err)
	}
}

func TestReach(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	probe := reach("https://" + ln.Addr().String())
	if err := probe(t.Context()); err != nil {
		t.Fatalf("a listening server was reported unreachable: %v", err)
	}
	ln.Close()
	if err := probe(t.Context()); err == nil {
		t.Fatal("a closed port was reported reachable")
	}
}

type blockedServer struct{ dummyServer }

func (s blockedServer) ListenTLS(string, string) (net.Listener, error) {
	_, err := s.listener.Accept()
	return nil, err
}

func TestCancelInterruptsListenTLS(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		ctx, cancel := context.WithTimeout(t.Context(), setupTimeout)
		defer cancel()
		start := time.Now()
		if _, err := listenTailnet(ctx, blockedServer{newDummyServer(testNode)}, false, reachable); reasonOf(err) != timedOut || time.Since(start) != setupTimeout {
			t.Fatal("ListenTLS did not unblock at cancellation")
		}
	})
}

func TestRealNodeLocalFailure(t *testing.T) {
	// tsnet rejects a non-directory before starting any control-plane I/O.
	file := filepath.Join(t.TempDir(), "not-a-directory")
	if err := os.WriteFile(file, nil, 0600); err != nil {
		t.Fatal(err)
	}
	s := tailnetNode{&tsnet.Server{Dir: file, UserLogf: logger.Discard, Logf: logger.Discard}}
	if _, err := listenTailnet(t.Context(), s, false, reachable); reasonOf(err) != internal {
		t.Fatalf("invalid state directory was not a setup failure: %v", err)
	}
}
