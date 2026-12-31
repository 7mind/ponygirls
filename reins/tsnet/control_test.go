package main

import (
	"bytes"
	"context"
	"io"
	"net"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// net.Pipe lacks CloseWrite. Make its read side see EOF after the test frame.
type requestPipe struct {
	net.Conn
	input io.Reader
}

func (p requestPipe) Read(b []byte) (int, error) { return p.input.Read(b) }

func memoryDial(c controller) func(int) net.Conn {
	return func(n int) net.Conn {
		client, server := net.Pipe()
		go handle(c, requestPipe{server, io.LimitReader(server, int64(n))})
		return client
	}
}

func exchange(t *testing.T, dial func(int) net.Conn, data []byte) wireGatewayReply {
	t.Helper()
	conn := dial(len(data))
	defer conn.Close()
	if _, err := conn.Write(data); err != nil {
		t.Fatal(err)
	}
	if unix, ok := conn.(*net.UnixConn); ok {
		if err := unix.CloseWrite(); err != nil {
			t.Fatal(err)
		}
	}
	data, err := io.ReadAll(conn)
	if err != nil || len(data) > maxReplyBytes {
		t.Fatalf("expected one bounded reply, got %d bytes, %v", len(data), err)
	}
	r := uebaReader{data: data}
	result := readGatewayReply(&r)
	if !r.complete() {
		t.Fatal("expected one complete UEBA reply")
	}
	return result
}

func message(id owner, operation wireNetworkRequest) []byte {
	return wireGatewayRequest{string(id), operation}.appendUEBA(nil)
}

func wireContract(t *testing.T, dial func(int) net.Conn) {
	t.Helper()
	id := testOwner("a")
	connect := wireNetworkRequestConnect{"tskey-auth-synthetic_A1"}
	valid := message(id, connect)
	badKey := func(s string) []byte { return message(id, wireNetworkRequestConnect{s}) }
	prefix := appendString([]byte{0}, string(id))
	for _, bad := range [][]byte{
		bytes.Replace(valid, []byte{1, 0}, []byte{0, 0}, 1), bytes.Replace(valid, []byte{1, 0}, []byte{2, 0}, 1),
		append(bytes.Clone(prefix), 255, 0), append(bytes.Clone(prefix), 1, 1), append(bytes.Clone(prefix), 1, 0),
		append([]byte{1}, valid[1:]...), append([]byte{0, 0xc0, 0}, valid[2:]...), []byte{0, 0xff, 0xff, 0xff, 0xff, 7},
		message(testOwner("A"), connect), message("../a", connect), badKey("tskey-client-synthetic_A1"), badKey("tskey-auth-"),
		badKey("tskey-auth-" + strings.Repeat("a", 513)), badKey("tskey-auth-x?baseURL=http://example.invalid"), badKey("tskey-auth-x\xff"),
		valid[:len(valid)-1], append(bytes.Clone(valid), 0), bytes.Repeat(valid, 2), append(bytes.Clone(valid), make([]byte, maxRequestBytes+1-len(valid))...),
		[]byte(`{"operation":"connect","owner":"` + string(id) + `","authKey":"tskey-auth-synthetic_A1"}` + "\n"),
	} {
		if got := exchange(t, dial, bad); got != (wireGatewayReplyInvalid{}) {
			t.Fatalf("accepted invalid input: %T", got)
		}
	}
	if got := exchange(t, dial, valid); got != (wireGatewayReplyStatus{State: wireNetworkStateConnecting}) {
		t.Fatalf("first enrollment: %+v", got)
	}
	if got := exchange(t, dial, valid); got != (wireGatewayReplyConflict{}) {
		t.Fatalf("duplicate enrollment: %+v", got)
	}
	for _, operation := range []wireNetworkRequest{wireNetworkRequestDisconnect{}, wireNetworkRequestStatus{}, wireNetworkRequestDisconnect{}} {
		if got := exchange(t, dial, message(id, operation)); got != (wireGatewayReplyStatus{State: wireNetworkStateOff}) {
			t.Fatalf("%T: %+v", operation, got)
		}
	}
}

func TestControlInProcess(t *testing.T) {
	m, err := restore(make(memoryRegistry), 1, dummyNode, waitForCancel, quiet)
	if err != nil {
		t.Fatal(err)
	}
	defer m.shutdown()
	wireContract(t, memoryDial(m))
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
	wireContract(t, func(int) net.Conn {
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
