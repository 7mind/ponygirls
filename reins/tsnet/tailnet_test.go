package main

import (
	"context"
	"net"
	"os"
	"path/filepath"
	"testing"
	"testing/synctest"
	"time"

	"tailscale.com/tsnet"
	"tailscale.com/types/logger"
)

func TestTailnetNeedsSelfHTTPS(t *testing.T) {
	for _, alter := range []func(dummyServer){
		func(s dummyServer) { s.status.CurrentTailnet.MagicDNSEnabled = false },
		func(s dummyServer) { s.status.CurrentTailnet = nil },
		func(s dummyServer) { s.status.CertDomains = nil },
		func(s dummyServer) { s.status.Self.DNSName = "another.tenant.ts.net." },
		func(s dummyServer) { s.status.Self = nil },
	} {
		s := newDummyServer(testNode)
		alter(s)
		if _, err := listenTailnet(t.Context(), s); err != unavailable {
			t.Fatalf("accepted node without own HTTPS name: %v", s.status)
		}
	}
	s := newDummyServer(testNode)
	s.status.CertDomains = append([]string{"other.tenant.ts.net"}, testNode)
	n, err := listenTailnet(t.Context(), s)
	if err != nil || n.host != testNode {
		t.Fatalf("did not select this node's DNS name: %v, %v", n, err)
	}
	n.close()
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
		if _, err := listenTailnet(ctx, blockedServer{newDummyServer(testNode)}); err != unavailable || time.Since(start) != setupTimeout {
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
	s := &tsnet.Server{Dir: file, UserLogf: logger.Discard, Logf: logger.Discard}
	if _, err := listenTailnet(t.Context(), s); err != unavailable {
		t.Fatalf("invalid state directory was not a setup failure: %v", err)
	}
}
