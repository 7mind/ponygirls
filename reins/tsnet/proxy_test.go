package main

import (
	"bufio"
	"context"
	"crypto/tls"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"
	"tailscale.com/net/memnet"
)

const (
	testNode        = "reins.tenant.ts.net"
	publicAuthority = "public.example:8443"
	testTarget      = "http://127.0.0.1:6033"
)

func TestGatewayConfiguration(t *testing.T) {
	for _, target := range []string{"http://localhost:80", "http://127.0.0.2:80", "http://127.0.0.1", "http://127.0.0.1:0", "http://127.0.0.1:65536", "http://user@127.0.0.1:80", testTarget + "/", testTarget + "?", testTarget + "#"} {
		if _, err := newGateway(target, "https://"+publicAuthority, localBackend{}); err != invalid {
			t.Errorf("accepted target %s", target)
		}
	}
	for _, origin := range []string{"http://public.example", "https://", "https://x:0", "https://user@x", "https://x/", "https://x#", "https://x?", "https://[example.com]:80"} {
		if _, err := newGateway(testTarget, origin, localBackend{}); err != invalid {
			t.Errorf("accepted origin %s", origin)
		}
	}
}

func proxyContract(t *testing.T, backend func(http.Handler) (string, http.RoundTripper)) {
	t.Helper()
	type received struct {
		host, uri, body string
		header          http.Header
	}
	seen := make(chan received, 1)
	target, transport := backend(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, err := io.ReadAll(r.Body)
		if err != nil {
			t.Error(err)
		}
		seen <- received{r.Host, r.URL.RequestURI(), string(body), r.Header.Clone()}
		w.Header().Add("Set-Cookie", "sid=login; Secure; HttpOnly")
		w.WriteHeader(http.StatusUnauthorized)
	}))
	g, err := newGateway(target, "https://"+publicAuthority, transport)
	if err != nil {
		t.Fatal(err)
	}
	h := g.handler(testNode)
	const path = "/api/auth?a=one%20two"
	const peer = "fd7a:115c:a1e0::3"
	const body = "\x00\x01\xff\n"
	const ueba = "application/x-baboon-ueba"
	request := func() *http.Request {
		r := httptest.NewRequest(http.MethodPost, path, strings.NewReader(body))
		r.TLS = &tls.ConnectionState{ServerName: testNode}
		r.Host = testNode
		r.RemoteAddr = "[" + peer + "]:1025"
		return r
	}
	for _, withOrigin := range []bool{false, true} {
		r := request()
		for _, field := range []string{"X-Forwarded-For", "X-Forwarded-Proto", "X-Forwarded-Host", "X-Real-IP", "Forwarded", "Tailscale-User-Login", "X-Forwarded-User", "X-Remote-User"} {
			r.Header.Set(field, "spoof")
		}
		r.Header.Set("Connection", "Origin")
		r.Header.Set("Cookie", "sid=untrusted")
		r.Header.Set("Accept", ueba)
		r.Header.Set("Content-Type", ueba)
		r.Header.Set("X-CSRF-Token", "csrf")
		r.Header.Set("Authorization", "Bearer synthetic")
		var origins []string
		if withOrigin {
			r.Header.Set("Origin", "https://"+testNode)
			origins = []string{"https://" + publicAuthority}
		}
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Code != http.StatusUnauthorized || w.Header().Get("Set-Cookie") != "sid=login; Secure; HttpOnly" {
			t.Fatalf("backend authentication response not preserved: %v", w.Result())
		}
		got := <-seen
		if got.host != publicAuthority || got.uri != path || got.body != body || !slices.Equal(got.header.Values("Origin"), origins) {
			t.Fatalf("request changed: %+v", got)
		}
		for name, value := range map[string]string{
			"X-Forwarded-For": peer, "X-Real-IP": peer, "X-Forwarded-Host": publicAuthority, "X-Forwarded-Proto": "https",
			"Cookie": r.Header.Get("Cookie"), "Authorization": r.Header.Get("Authorization"), "X-CSRF-Token": r.Header.Get("X-CSRF-Token"),
			"Accept": ueba, "Content-Type": ueba,
		} {
			if !slices.Equal(got.header.Values(name), []string{value}) {
				t.Errorf("wrong %s: %v", name, got.header.Values(name))
			}
		}
		for name, values := range got.header {
			if slices.Contains(values, "spoof") {
				t.Errorf("trusted caller's %s", name)
			}
		}
	}
	for _, change := range []func(*http.Request){
		func(r *http.Request) { r.Host = "another.tenant.ts.net" },
		func(r *http.Request) { r.Host += ":443" },
		func(r *http.Request) { r.TLS.ServerName = "another.tenant.ts.net" },
		func(r *http.Request) { r.TLS = nil },
		func(r *http.Request) { r.Header.Set("Origin", "") },
		func(r *http.Request) { r.Header.Set("Origin", "null") },
		func(r *http.Request) { r.Header.Set("Origin", "https://"+publicAuthority) },
		func(r *http.Request) { r.Header.Set("Origin", "http://"+testNode) },
		func(r *http.Request) { r.Header.Set("Origin", "https://"+testNode+"/") },
		func(r *http.Request) {
			r.Header.Set("Origin", "https://"+testNode)
			r.Header.Add("Origin", "https://"+testNode)
		},
		func(r *http.Request) { r.Header.Set("Upgrade", "other") },
		func(r *http.Request) { r.Method = http.MethodConnect },
		func(r *http.Request) { r.URL.Scheme = "https"; r.URL.Host = "example.invalid" },
	} {
		r := request()
		change(r)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Code < 400 || w.Code >= 500 || len(seen) != 0 {
			t.Fatalf("forwarded or failed to refuse: %v", r)
		}
	}
}

func TestMemoryProxy(t *testing.T) {
	proxyContract(t, func(h http.Handler) (string, http.RoundTripper) { return testTarget, localBackend{h} })
}

func TestHTTPProxy(t *testing.T) {
	proxyContract(t, func(h http.Handler) (string, http.RoundTripper) {
		s := httptest.NewServer(h)
		t.Cleanup(s.Close)
		return s.URL, &http.Transport{}
	})
}

func TestGeneralOptionsCannotBypassAdmission(t *testing.T) {
	g, err := newGateway(testTarget, "https://"+publicAuthority, localBackend{http.NotFoundHandler()})
	if err != nil {
		t.Fatal(err)
	}
	ln := memnet.Listen(testNode + ":443")
	ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
	done := make(chan struct{})
	go func() {
		g.serve(ctx, endpoint{host: testNode, listener: ln})
		close(done)
	}()
	defer func() { cancel(); <-done }()
	conn, err := ln.Dial(ctx, "tcp", testNode+":443")
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	if _, err := io.WriteString(conn, "OPTIONS * HTTP/1.1\r\nHost: foreign.invalid\r\nConnection: close\r\n\r\n"); err != nil {
		t.Fatal(err)
	}
	resp, err := http.ReadResponse(bufio.NewReader(conn), nil)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusMisdirectedRequest {
		t.Fatalf("foreign host got %s", resp.Status)
	}
}

func TestDisconnectWebSocket(t *testing.T) {
	ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
	defer cancel()
	protocols := []string{"reins.synthetic"}
	closed := make(chan error, 1)
	backend := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Host != publicAuthority || r.Header.Get("Origin") != "https://"+publicAuthority || r.Header.Get("Cookie") != "sid=synthetic" {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		ws, err := websocket.Accept(w, r, &websocket.AcceptOptions{Subprotocols: protocols})
		if err != nil {
			t.Error(err)
			return
		}
		defer ws.CloseNow()
		kind, data, err := ws.Read(ctx)
		if err != nil {
			t.Error(err)
			return
		}
		if err := ws.Write(ctx, kind, data); err != nil {
			t.Error(err)
			return
		}
		_, _, err = ws.Read(ctx)
		closed <- err
	}))
	defer backend.Close()
	g, err := newGateway(backend.URL, "https://"+publicAuthority, &http.Transport{})
	if err != nil {
		t.Fatal(err)
	}
	// Use httptest's synthetic certificate and trust roots; no real DNS lookup.
	cert := httptest.NewTLSServer(http.NotFoundHandler())
	defer cert.Close()
	client := cert.Client()
	const name = "example.com"
	client.Transport.(*http.Transport).TLSClientConfig.ServerName = name
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	m, err := restore(make(memoryRegistry), 1, func(context.Context, owner, string) (endpoint, error) {
		return endpoint{host: name, listener: tls.NewListener(ln, cert.TLS.Clone()), close: ln.Close}, nil
	}, g.serve, quiet)
	if err != nil {
		t.Fatal(err)
	}
	defer m.shutdown()
	id := testOwner("c")
	if _, err := m.Connect(id, "synthetic"); err != nil {
		t.Fatal(err)
	}
	ws, _, err := websocket.Dial(ctx, "wss://"+ln.Addr().String()+"/api/v1/browser", &websocket.DialOptions{
		Host: name, HTTPClient: client, Subprotocols: protocols, HTTPHeader: http.Header{"Cookie": {"sid=synthetic"}, "Origin": {"https://" + name}},
	})
	if err != nil {
		t.Fatal(err)
	}
	defer ws.CloseNow()
	const payload = "\x00\xff\n"
	if err := ws.Write(ctx, websocket.MessageBinary, []byte(payload)); err != nil {
		t.Fatal(err)
	}
	if kind, data, err := ws.Read(ctx); err != nil || kind != websocket.MessageBinary || string(data) != payload || ws.Subprotocol() != protocols[0] {
		t.Fatalf("upgrade/echo: %q, %v", data, err)
	}
	if _, err := m.Disconnect(id); err != nil {
		t.Fatal(err)
	}
	if _, _, err := ws.Read(ctx); err == nil || ctx.Err() != nil {
		t.Fatal("frontend WebSocket outlived disconnect")
	}
	select {
	case err := <-closed:
		if err == nil || ctx.Err() != nil {
			t.Fatal("backend WebSocket outlived disconnect")
		}
	case <-ctx.Done():
		t.Fatal("backend is still waiting")
	}
}
