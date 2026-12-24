package main

import (
	"context"
	"maps"
	"net"
	"net/http"
	"net/http/httptest"
	"slices"

	"tailscale.com/ipn/ipnstate"
	"tailscale.com/net/memnet"
)

type memoryRegistry map[owner]struct{}

func (r memoryRegistry) Enabled() ([]owner, error) { return slices.Collect(maps.Keys(r)), nil }

func (r memoryRegistry) Add(id owner) error {
	if _, ok := r[id]; ok {
		return conflict
	}
	r[id] = struct{}{}
	return nil
}

func (r memoryRegistry) Forget(id owner) error {
	delete(r, id)
	return nil
}

type localBackend struct{ http.Handler }

func (b localBackend) RoundTrip(req *http.Request) (*http.Response, error) {
	w := httptest.NewRecorder()
	b.ServeHTTP(w, req)
	return w.Result(), nil
}

type dummyServer struct {
	status   *ipnstate.Status
	listener net.Listener
}

func (s dummyServer) Up(context.Context) (*ipnstate.Status, error) { return s.status, nil }
func (s dummyServer) Close() error                                 { return s.listener.Close() }
func (s dummyServer) ListenTLS(network, addr string) (net.Listener, error) {
	if network != "tcp" || addr != ":443" {
		return nil, invalid
	}
	return s.listener, nil
}

func newDummyServer(host string) dummyServer {
	return dummyServer{status: &ipnstate.Status{
		Self:           &ipnstate.PeerStatus{DNSName: host + "."},
		CurrentTailnet: &ipnstate.TailnetStatus{MagicDNSEnabled: true},
		CertDomains:    []string{host},
	}, listener: memnet.Listen(host + ":443")}
}

// The key that the dummy tailnet refuses, for protocol tests of a failed
// enrollment. The Reins server's own stand-in gateway refuses the same key.
const dummyRefusedKey = "tskey-auth-refused"

func dummyNode(ctx context.Context, id owner, key string) (endpoint, error) {
	if key == dummyRefusedKey {
		return endpoint{}, &setupError{reason: refused, detail: "invalid key: the dummy tailnet refuses this key"}
	}
	return listenTailnet(ctx, newDummyServer("reins-"+string(id[:16])+".test.ts.net"), key == "", func(context.Context) error { return nil })
}
