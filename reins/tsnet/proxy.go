package main

import (
	"bufio"
	"context"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/httputil"
	"net/netip"
	"net/url"
	"strconv"
	"strings"
	"time"

	"tailscale.com/util/dnsname"
)

type gateway struct {
	proxy *httputil.ReverseProxy
}

func validPort(raw string) bool {
	n, err := strconv.ParseUint(raw, 10, 16)
	return err == nil && n > 0 && raw == strconv.Itoa(int(n))
}

func newGateway(target, origin string, transport http.RoundTripper) (*gateway, error) {
	upstream, err := url.Parse(target)
	if err != nil || !validPort(upstream.Port()) || target != "http://127.0.0.1:"+upstream.Port() {
		return nil, invalid
	}
	public, err := url.Parse(origin)
	if err != nil || origin != "https://"+public.Host || dnsname.ValidHostname(public.Hostname()) != nil ||
		(public.Host != public.Hostname() && !validPort(public.Port())) {
		return nil, invalid
	}
	proxy := &httputil.ReverseProxy{
		Transport: transport,
		ErrorLog:  log.New(io.Discard, "", 0),
		Rewrite: func(p *httputil.ProxyRequest) {
			p.SetURL(upstream)
			p.Out.Host = public.Host
			p.Out.Trailer = nil
			h := p.Out.Header
			for k := range h {
				if strings.HasPrefix(k, "X-Forwarded-") || strings.HasPrefix(k, "Tailscale-") || strings.HasPrefix(k, "X-Tailscale-") ||
					k == "Remote-User" || k == "X-Remote-User" || k == "X-Authenticated-User" {
					delete(h, k)
				}
			}
			p.SetXForwarded()
			h.Set("X-Forwarded-Host", public.Host)
			h.Set("X-Real-IP", h.Get("X-Forwarded-For"))
			// Use the checked inbound value even if Connection listed Origin
			// as hop-by-hop. An absent Origin must stay absent.
			if len(p.In.Header.Values("Origin")) != 0 {
				h.Set("Origin", origin)
			}
		},
	}
	return &gateway{proxy: proxy}, nil
}

func (g *gateway) handler(host string) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.TLS == nil || r.TLS.ServerName != host || r.Host != host {
			w.WriteHeader(http.StatusMisdirectedRequest)
			return
		}
		origins := r.Header.Values("Origin")
		if len(origins) > 1 || len(origins) == 1 && origins[0] != "https://"+host {
			w.WriteHeader(http.StatusForbidden)
			return
		}
		if _, err := netip.ParseAddrPort(r.RemoteAddr); err != nil || r.Method == http.MethodConnect || r.URL.IsAbs() || r.URL.Host != "" {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		if upgrade := r.Header.Values("Upgrade"); len(upgrade) > 0 {
			if len(upgrade) != 1 || !strings.EqualFold(upgrade[0], "websocket") {
				w.WriteHeader(http.StatusBadRequest)
				return
			}
			w = upgradeWriter{w, r.Context()}
		}
		g.proxy.ServeHTTP(w, r)
	})
}

// Server.Close omits hijacked connections. Cancellation must also interrupt
// a WebSocket blocked writing to a client that has stopped reading.
type upgradeWriter struct {
	http.ResponseWriter
	ctx context.Context
}

func (w upgradeWriter) Unwrap() http.ResponseWriter { return w.ResponseWriter }

func (w upgradeWriter) Hijack() (net.Conn, *bufio.ReadWriter, error) {
	conn, rw, err := http.NewResponseController(w.ResponseWriter).Hijack()
	if err == nil {
		context.AfterFunc(w.ctx, func() { conn.Close() })
	}
	return conn, rw, err
}

func (g *gateway) serve(ctx context.Context, node endpoint) {
	srv := &http.Server{
		Handler:                      g.handler(node.host),
		DisableGeneralOptionsHandler: true,
		BaseContext:                  func(net.Listener) context.Context { return ctx },
		ErrorLog:                     g.proxy.ErrorLog,
		ReadHeaderTimeout:            15 * time.Second,
		IdleTimeout:                  2 * time.Minute,
		MaxHeaderBytes:               16 << 10,
	}
	stop := context.AfterFunc(ctx, func() { srv.Close() })
	defer stop()
	defer srv.Close()
	// Any exit while still enrolled is a failed node, handled by manager.run.
	srv.Serve(node.listener)
}
