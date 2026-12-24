package main

import (
	"context"
	"errors"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"time"

	"tailscale.com/ipn"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/net/tshttpproxy"
	"tailscale.com/tsnet"
	"tailscale.com/types/logger"
	"tailscale.com/util/dnsname"
)

const (
	// Kept back from the setup deadline, so that a node that did not come up
	// is explained before its enrollment is published as failed.
	diagnosisReserve = 10 * time.Second
	probeTimeout     = 5 * time.Second
	maxDetail        = 200
)

type tailnetServer interface {
	Up(context.Context) (*ipnstate.Status, error)
	ListenTLS(string, string) (net.Listener, error)
	Close() error
}

// How Up ended without a running node, as far as the node itself could tell.
type (
	refusal struct{ message string }  // the coordination server's own words
	stalled struct{ state ipn.State } // where the node was when its wait ended
)

func (e refusal) Error() string { return e.message }
func (e stalled) Error() string { return "still " + e.state.String() }

// Evidence that the coordination server cannot be reached. Nil when it can,
// and when a direct connection would prove nothing.
type probe func(context.Context) error

func listenTailnet(ctx context.Context, s tailnetServer, saved bool, reach probe) (endpoint, error) {
	fail := func(why reason, detail string, cause error) (endpoint, error) {
		s.Close()
		return endpoint{}, &setupError{why, detail, cause}
	}
	up := ctx
	if deadline, ok := ctx.Deadline(); ok {
		var cancel context.CancelFunc
		up, cancel = context.WithDeadline(ctx, deadline.Add(-diagnosisReserve))
		defer cancel()
	}
	st, err := s.Up(up)
	switch {
	case err != nil:
		return fail(diagnose(ctx, err, saved, reach))
	case ctx.Err() != nil:
		return fail(timedOut, "", nil)
	case st.Self == nil || st.CurrentTailnet == nil:
		return fail(internal, "", errors.New("the node reported no tailnet"))
	case !st.CurrentTailnet.MagicDNSEnabled:
		return fail(magicDNSOff, "", nil)
	}
	host := strings.TrimSuffix(st.Self.DNSName, ".")
	if dnsname.ValidHostname(host) != nil || !strings.HasSuffix(host, ".ts.net") || !slices.Contains(st.CertDomains, host) {
		return fail(httpsOff, "", nil)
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
		if ctx.Err() != nil {
			return endpoint{}, &setupError{reason: timedOut}
		}
		return endpoint{}, &setupError{reason: internal, cause: err}
	}
	return endpoint{host: host, listener: ln, close: closeNode}, nil
}

// diagnose explains a node that did not come up. Only a wait that lasted
// until its deadline is examined; a node stopped on request is not.
func diagnose(ctx context.Context, err error, saved bool, reach probe) (reason, string, error) {
	var no refusal
	var wait stalled
	switch {
	case errors.As(err, &no):
		return refused, clean(no.message), err
	case ctx.Err() != nil:
		return timedOut, "", nil
	case !errors.As(err, &wait) && errors.Is(err, context.DeadlineExceeded):
		return timedOut, "", err // the library's own wait gave up at the deadline
	case !errors.As(err, &wait):
		return internal, "", err // the node failed by itself
	case wait.state == ipn.NeedsMachineAuth:
		return approvalPending, "", err
	case wait.state == ipn.NeedsLogin || wait.state == ipn.NoState:
		// Before sign-in the node cannot tell an unanswered request from a slow one.
		limited, cancel := context.WithTimeout(ctx, probeTimeout)
		cause := reach(limited)
		cancel()
		if ctx.Err() != nil { // a probe cut short proves nothing
			return timedOut, "", nil
		}
		if cause != nil {
			return unreachable, "", cause
		}
		// With a key, NeedsLogin is where every node starts and says nothing.
		// Without one, the node waits for a sign-in that nobody will perform.
		if saved && wait.state == ipn.NeedsLogin {
			return nodeInvalid, "", err
		}
	}
	return timedOut, "", err
}

// clean bounds text that the coordination server or a library produced before
// it reaches the owner's browser or the log: printable ASCII, and never
// anything shaped like a Tailscale key.
func clean(text string) string {
	var b strings.Builder
	for len(text) > 0 {
		if rest, ok := strings.CutPrefix(text, "tskey-"); ok {
			b.WriteString("tskey-[redacted]")
			text = strings.TrimLeft(rest, keyAlphabet)
			continue
		}
		c := text[0]
		if c < ' ' || c > '~' {
			c = '?'
		}
		b.WriteByte(c)
		text = text[1:]
	}
	return b.String()[:min(b.Len(), maxDetail)]
}

// reach returns a probe that opens a plain TCP connection to the coordination
// server. Behind an HTTP proxy that proves nothing, so nothing is claimed.
func reach(controlURL string, proxy func(*http.Request) (*url.URL, error)) probe {
	return func(ctx context.Context) error {
		request, err := http.NewRequestWithContext(ctx, http.MethodGet, controlURL, nil)
		if err != nil {
			return nil
		}
		if via, err := proxy(request); err != nil || via != nil {
			return nil
		}
		port := request.URL.Port()
		if port == "" {
			port = "443"
		}
		conn, err := new(net.Dialer).DialContext(ctx, "tcp", net.JoinHostPort(request.URL.Hostname(), port))
		if err != nil {
			return err
		}
		return conn.Close()
	}
}

// tsnet.Server.Up reports the coordination server's answer only inside an
// error text, and not where a wait ended. Watch the notifications it watches.
type tailnetNode struct{ *tsnet.Server }

func (n tailnetNode) Up(ctx context.Context) (*ipnstate.Status, error) {
	lc, err := n.LocalClient() // starts the node
	if err != nil {
		return nil, err
	}
	bus, err := lc.WatchIPNBus(ctx, ipn.NotifyInitialState)
	if err != nil {
		return nil, err
	}
	defer bus.Close()
	if err := settle(ctx, bus.Next); err != nil {
		return nil, err
	}
	return n.Server.Up(ctx)
}

// settle follows a node's notifications until it runs. Otherwise it returns
// the coordination server's refusal, where the node stood when ctx ended, or
// the error of the notifications themselves.
func settle(ctx context.Context, next func() (ipn.Notify, error)) error {
	for last := ipn.NoState; last != ipn.Running; {
		event, err := next()
		switch {
		case err != nil && ctx.Err() != nil:
			return stalled{last}
		case err != nil:
			return err
		case event.ErrMessage != nil:
			return refusal{*event.ErrMessage}
		case event.State != nil:
			last = *event.State
		}
	}
	return nil
}

func tailnetNodes(dirs diskRegistry) attachNode {
	return func(ctx context.Context, id owner, key string) (endpoint, error) {
		dir := dirs.path(id)
		if key == "" {
			state, err := os.Lstat(filepath.Join(dir, "tailscaled.state"))
			if err != nil || !state.Mode().IsRegular() || state.Size() == 0 {
				return endpoint{}, &setupError{reason: nodeInvalid, cause: errors.New("no saved node state")}
			}
		}
		return listenTailnet(ctx, tailnetNode{&tsnet.Server{
			Dir: dir, Hostname: "reins", AuthKey: key,
			ControlURL: ipn.DefaultControlURL,
			Logf:       logger.Discard, UserLogf: logger.Discard,
		}}, key == "", reach(ipn.DefaultControlURL, tshttpproxy.ProxyFromEnvironment))
	}
}
