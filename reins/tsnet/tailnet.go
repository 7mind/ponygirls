package main

import (
	"context"
	"net"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"

	"tailscale.com/ipn"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/tsnet"
	"tailscale.com/types/logger"
	"tailscale.com/util/dnsname"
)

type tailnetServer interface {
	Up(context.Context) (*ipnstate.Status, error)
	ListenTLS(string, string) (net.Listener, error)
	Close() error
}

func listenTailnet(ctx context.Context, s tailnetServer) (endpoint, error) {
	st, err := s.Up(ctx)
	if err != nil || ctx.Err() != nil || st.Self == nil || st.CurrentTailnet == nil || !st.CurrentTailnet.MagicDNSEnabled {
		s.Close()
		return endpoint{}, unavailable
	}
	host := strings.TrimSuffix(st.Self.DNSName, ".")
	if dnsname.ValidHostname(host) != nil || !strings.HasSuffix(host, ".ts.net") || !slices.Contains(st.CertDomains, host) {
		s.Close()
		return endpoint{}, unavailable
	}
	// ListenTLS calls Up again with context.Background. Start has completed
	// above, so the node can now be closed to interrupt that wait.
	closeNode := sync.OnceValue(s.Close)
	stop := context.AfterFunc(ctx, func() { closeNode() })
	ln, err := s.ListenTLS("tcp", ":443")
	if !stop() || err != nil || ctx.Err() != nil {
		if ln != nil {
			ln.Close()
		}
		closeNode()
		return endpoint{}, unavailable
	}
	return endpoint{host: host, listener: ln, close: closeNode}, nil
}

func tailnetNodes(dirs diskRegistry) attachNode {
	return func(ctx context.Context, id owner, key string) (endpoint, error) {
		dir := dirs.path(id)
		if key == "" {
			state, err := os.Lstat(filepath.Join(dir, "tailscaled.state"))
			if err != nil || !state.Mode().IsRegular() || state.Size() == 0 {
				return endpoint{}, unavailable
			}
		}
		return listenTailnet(ctx, &tsnet.Server{
			Dir: dir, Hostname: "reins", AuthKey: key,
			ControlURL: ipn.DefaultControlURL,
			Logf:       logger.Discard, UserLogf: logger.Discard,
		})
	}
}
