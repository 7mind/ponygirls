package main

import (
	"context"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func exchange(t *testing.T, conn net.Conn, line string) string {
	t.Helper()
	defer conn.Close()
	if _, err := io.WriteString(conn, line); err != nil {
		t.Fatal(err)
	}
	reply, err := io.ReadAll(conn)
	if err != nil || !strings.HasSuffix(string(reply), "\n") || strings.Count(string(reply), "\n") != 1 {
		t.Fatalf("expected one complete line, got %q, %v", reply, err)
	}
	return strings.TrimSuffix(string(reply), "\n")
}

func wireContract(t *testing.T, dial func() net.Conn) {
	t.Helper()
	valid := fmt.Sprintf(`{"operation":"connect","owner":"%s","authKey":"tskey-auth-synthetic_A1"}`, testOwner("a"))
	change := func(before, after string) string { return strings.Replace(valid, before, after, 1) }
	for _, bad := range []string{
		change("connect", "status"), change("connect", "disconnect"), change("connect", "unknown"),
		change("connect", "CONNECT"), change("owner", "Owner"), change("owner", `extra":1,"owner`),
		change(`"owner":`, `"owner":"a","owner":`), change("authKey", "authkey"),
		change(string(testOwner("a")), string(testOwner("A"))), change(string(testOwner("a")), "../a"),
		change("tskey-auth-", "tskey-client-"), change("synthetic_A1", ""), change("synthetic_A1", strings.Repeat("a", 513)),
		change("synthetic_A1", "x?baseURL=http://example.invalid"), change("synthetic_A1", "x\xff"),
		change(`"tskey-auth-synthetic_A1"`, `null`), valid + "{}", strings.Repeat(" ", maxLine-len(valid)) + valid,
	} {
		if reply := exchange(t, dial(), bad+"\n"); reply != `{"error":"invalid"}` {
			t.Fatalf("invalid input: %q, got %q", bad, reply)
		}
	}
	if reply := exchange(t, dial(), valid+"\n"); reply != `{"state":"connecting","url":""}` {
		t.Fatalf("first enrollment: %s", reply)
	}
	if reply := exchange(t, dial(), valid+"\n"); reply != `{"error":"conflict"}` {
		t.Fatalf("duplicate enrollment: %s", reply)
	}
	for _, operation := range []string{"disconnect", "status", "disconnect"} {
		line := fmt.Sprintf(`{"operation":"%s","owner":"%s","authKey":""}`, operation, testOwner("a"))
		if reply := exchange(t, dial(), line+"\n"); reply != `{"state":"off","url":""}` {
			t.Fatalf("%s: %s", operation, reply)
		}
	}
}

func TestControlInProcess(t *testing.T) {
	m, err := restore(make(memoryRegistry), 1, dummyNode, waitForCancel, quiet)
	if err != nil {
		t.Fatal(err)
	}
	defer m.shutdown()
	wireContract(t, func() net.Conn {
		client, server := net.Pipe()
		go handle(m, server)
		return client
	})
}

func TestControlUnix(t *testing.T) {
	path := filepath.Join(t.TempDir(), "private", "reins.sock")
	ln, err := listenControl(path)
	if err != nil {
		t.Fatal(err)
	}
	m, err := restore(make(memoryRegistry), 1, dummyNode, waitForCancel, quiet)
	if err != nil {
		t.Fatal(err)
	}
	defer m.shutdown()
	ctx, cancel := context.WithCancel(t.Context())
	done := make(chan error)
	go func() { done <- serveControl(ctx, ln, m) }()
	defer func() {
		cancel()
		if err := <-done; err != nil {
			t.Fatal(err)
		}
	}()
	if info, err := os.Stat(path); err != nil || info.Mode().Perm() != 0600 {
		t.Fatalf("control socket not private: %v, %v", info, err)
	}
	if other, err := listenControl(path); err == nil {
		other.Close()
		t.Fatal("replaced a live socket")
	}
	wireContract(t, func() net.Conn {
		conn, err := net.Dial("unix", path)
		if err != nil {
			t.Fatal(err)
		}
		return conn
	})
}

func TestControlRestart(t *testing.T) {
	path := filepath.Join(t.TempDir(), "control.sock")
	if err := os.Chmod(filepath.Dir(path), 0700); err != nil {
		t.Fatal(err)
	}
	stale, err := net.ListenUnix("unix", &net.UnixAddr{Name: path, Net: "unix"})
	if err != nil {
		t.Fatal(err)
	}
	stale.SetUnlinkOnClose(false)
	if err := stale.Close(); err != nil {
		t.Fatal(err)
	}
	ln, err := listenControl(path)
	if err != nil {
		t.Fatal(err)
	}
	ln.Close()
	if err := os.WriteFile(path, []byte("owned fixture"), 0600); err != nil {
		t.Fatal(err)
	}
	if other, err := listenControl(path); err == nil {
		other.Close()
		t.Fatal("replaced a regular file")
	}
	if data, err := os.ReadFile(path); err != nil || string(data) != "owned fixture" {
		t.Fatal("modified a regular file")
	}
}

func TestControlPrivateParent(t *testing.T) {
	path := filepath.Join(t.TempDir(), "control.sock")
	if err := os.Chmod(filepath.Dir(path), 0755); err != nil {
		t.Fatal(err)
	}
	if ln, err := listenControl(path); err == nil {
		ln.Close()
		t.Fatal("accepted an exposed parent")
	}
}
