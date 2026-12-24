package main

import (
	"bytes"
	"context"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"tailscale.com/feature/buildfeatures"
)

func daemonArgs(dir string) []string {
	return []string{"--socket", filepath.Join(dir, "run", "control.sock"), "--state-dir", filepath.Join(dir, "state"),
		"--target", testTarget, "--origin", "https://" + publicAuthority}
}

func TestCommandBeforeLaunch(t *testing.T) {
	unexpected := func(config) error { t.Fatal("launched daemon before validating arguments"); return nil }
	for _, flag := range []string{"-h", "--help"} {
		var out, diag bytes.Buffer
		if code := command([]string{flag}, &out, &diag, unexpected); code != 0 || out.Len() == 0 || diag.Len() != 0 {
			t.Fatalf("help: exit %d, out %q, err %q", code, &out, &diag)
		}
	}
	base := daemonArgs(t.TempDir())
	for _, args := range [][]string{nil, {"--unknown"}, append(base, "extra"), append(base, "--max-nodes", "0"),
		append(base, "--max-nodes", "tskey-auth-synthetic"), append(base, "--target", "http://example.invalid:8000"),
		append(base, "--origin", "http://example.invalid"), append(base, "--socket", "relative.sock")} {
		var out, diag bytes.Buffer
		if code := command(args, &out, &diag, unexpected); code != 2 || out.Len() != 0 || strings.Count(diag.String(), "\n") != 2 || strings.Contains(diag.String(), "tskey-") {
			t.Fatalf("usage: exit %d, out %q, err %q", code, &out, &diag)
		}
	}
}

func TestEnrollmentLinesGoToStandardError(t *testing.T) {
	var out, diag bytes.Buffer
	code := command(append(daemonArgs(t.TempDir()), "--dummy"), &out, &diag, func(c config) error {
		c.logf("node %s: online", "an-owner")
		return nil
	})
	if code != 0 || out.Len() != 0 || !strings.HasSuffix(diag.String(), "node an-owner: online\n") {
		t.Fatalf("exit %d, out %q, err %q", code, &out, &diag)
	}
}

func TestEmptyDaemonWiring(t *testing.T) {
	for _, dummy := range []bool{false, true} {
		dir := t.TempDir()
		args := daemonArgs(dir)
		if dummy {
			args = append(args, "--dummy")
		}
		ctx, cancel := context.WithCancel(t.Context())
		cancel()
		code := command(args, io.Discard, io.Discard, func(c config) error { return run(ctx, c) })
		_, stateErr := os.Stat(filepath.Join(dir, "state"))
		if !dummy && (buildfeatures.HasLogTail || !buildfeatures.HasACME) {
			if code != 1 || !os.IsNotExist(stateErr) {
				t.Fatal("real mode started without safe build features")
			}
		} else if code != 0 || dummy && !os.IsNotExist(stateErr) || !dummy && stateErr != nil {
			t.Fatalf("dummy=%t, exit=%d, state=%v", dummy, code, stateErr)
		}
	}
}
