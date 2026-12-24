package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"

	"tailscale.com/feature/buildfeatures"
)

type config struct {
	socket, state string
	limit         int
	dummy         bool
	serve         serveNode
	logf          func(string, ...any)
}

func command(args []string, stdout, stderr io.Writer, launch func(config) error) int {
	var c config
	flags := flag.NewFlagSet("reins-tsnet", flag.ContinueOnError)
	flags.SetOutput(io.Discard)
	flags.StringVar(&c.socket, "socket", "", "absolute `path` to the private control socket")
	flags.StringVar(&c.state, "state-dir", "", "absolute `path` to the dedicated private state directory")
	target := flags.String("target", "", "loopback Reins HTTP `origin` (http://127.0.0.1:PORT)")
	origin := flags.String("origin", "", "canonical public HTTPS `origin` (https://HOST[:PORT])")
	flags.IntVar(&c.limit, "max-nodes", 64, "maximum enabled node `count`")
	flags.BoolVar(&c.dummy, "dummy", false, "use in-memory nodes and storage for testing")
	usage := func(reason string) int {
		fmt.Fprintf(stderr, "reins-tsnet: %s\nTry 'reins-tsnet --help'.\n", reason)
		return 2
	}
	if err := flags.Parse(args); err == flag.ErrHelp {
		fmt.Fprintln(stdout, "Serve Reins over isolated Tailscale HTTPS listeners.\nUsage: reins-tsnet --socket PATH --state-dir DIR --target URL --origin URL [options]")
		flags.SetOutput(stdout)
		flags.PrintDefaults()
		return 0
	} else if err != nil || flags.NArg() != 0 {
		return usage("unknown option, invalid value or unexpected argument")
	}
	if !filepath.IsAbs(c.socket) || filepath.Clean(c.socket) != c.socket || !filepath.IsAbs(c.state) || filepath.Clean(c.state) != c.state {
		return usage("--socket and --state-dir require absolute paths without redundant components")
	}
	if c.limit < 1 {
		return usage("--max-nodes must be positive")
	}
	var backend http.RoundTripper
	if c.dummy {
		backend = localBackend{http.NotFoundHandler()}
	} else {
		transport := &http.Transport{ResponseHeaderTimeout: 30 * time.Second, IdleConnTimeout: 90 * time.Second}
		defer transport.CloseIdleConnections()
		backend = transport
	}
	gateway, err := newGateway(*target, *origin, backend)
	if err != nil {
		return usage("invalid loopback target or public HTTPS origin")
	}
	c.serve = gateway.serve
	c.logf = log.New(stderr, "reins-tsnet: ", 0).Printf
	if err := launch(c); err != nil {
		fmt.Fprintln(stderr, "reins-tsnet:", err)
		return 1
	}
	return 0
}

func run(ctx context.Context, c config) error {
	var store registry
	var attach attachNode
	if c.dummy {
		store, attach = make(memoryRegistry), dummyNode
	} else {
		if buildfeatures.HasLogTail || !buildfeatures.HasACME {
			return errors.New("real nodes require a build with ts_omit_logtail and ACME support")
		}
		// With empty AuthKey on restore tsnet otherwise falls back to
		// process-wide credentials, potentially attaching the wrong tailnet.
		for _, key := range []string{"TS_AUTHKEY", "TS_AUTH_KEY", "TS_CLIENT_SECRET", "TS_CLIENT_ID", "TS_ID_TOKEN", "TS_AUDIENCE", "TSNET_FORCE_LOGIN"} {
			if os.Unsetenv(key) != nil {
				return errors.New("cannot isolate node authentication")
			}
		}
		dirs := diskRegistry(c.state)
		store, attach = dirs, tailnetNodes(dirs)
	}
	ln, err := listenControl(c.socket)
	if err != nil {
		return errors.New("cannot bind private control socket")
	}
	defer ln.Close()
	if !c.dummy {
		lock, err := lockDir(c.state)
		if err != nil {
			return errors.New("cannot acquire private node state directory")
		}
		defer lock.Close()
	}
	m, err := restore(store, c.limit, attach, c.serve, c.logf)
	if err != nil {
		return errors.New("cannot restore node directories; check permissions and node limit")
	}
	defer m.shutdown()
	if err := serveControl(ctx, ln, m); err != nil {
		return errors.New("control socket failed")
	}
	return nil
}

func main() {
	os.Exit(command(os.Args[1:], os.Stdout, os.Stderr, func(c config) error {
		log.SetOutput(io.Discard)
		ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
		defer cancel()
		return run(ctx, c)
	}))
}
