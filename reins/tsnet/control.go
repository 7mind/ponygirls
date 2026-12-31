package main

import (
	"bufio"
	"context"
	"errors"
	"io"
	"net"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"
)

const (
	maxRequestBytes = 8192
	maxReplyBytes   = 4096
	controlTimeout  = 10 * time.Second
	keyAlphabet     = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-"
)

func execute(c controller, data []byte) (status, error) {
	r := uebaReader{data: data}
	request := readGatewayRequest(&r)
	id := owner(request.Owner)
	if !r.complete() || !id.valid() {
		return status{}, invalid
	}
	switch operation := request.Operation.(type) {
	case wireNetworkRequestConnect:
		tail, ok := strings.CutPrefix(operation.AuthKey, "tskey-auth-")
		if !ok || len(tail) < 1 || len(tail) > 512 || strings.Trim(tail, keyAlphabet) != "" {
			return status{}, invalid
		}
		return c.Connect(id, operation.AuthKey)
	case wireNetworkRequestStatus:
		return c.Status(id), nil
	case wireNetworkRequestDisconnect:
		return c.Disconnect(id)
	default:
		return status{}, invalid
	}
}

func optionalText(s string) *string {
	if s == "" {
		return nil
	}
	return &s
}

func reply(s status, err error) wireGatewayReply {
	switch err {
	case invalid:
		return wireGatewayReplyInvalid{}
	case conflict:
		return wireGatewayReplyConflict{}
	case nil:
		var state wireNetworkState
		switch s.State {
		case "off":
			state = wireNetworkStateOff
		case "connecting":
			state = wireNetworkStateConnecting
		case "online":
			state = wireNetworkStateOnline
		case "failed":
			state = wireNetworkStateFailed
		default:
			return wireGatewayReplyUnavailable{}
		}
		return wireGatewayReplyStatus{state, s.URL, optionalText(string(s.Reason)), optionalText(s.Detail)}
	default:
		return wireGatewayReplyUnavailable{}
	}
}

// One value per direction. Wait for the caller's half-close before any
// effects, so a valid prefix followed by more bytes is not a request.
func control(c controller, src io.Reader) wireGatewayReply {
	in := bufio.NewReader(src)
	// Reject an invalid compact product header even if the peer waits for
	// a reply without closing its write side.
	if first, err := in.Peek(1); err != nil || first[0] != 0 {
		return wireGatewayReplyInvalid{}
	}
	data, err := io.ReadAll(io.LimitReader(in, maxRequestBytes+1))
	if err != nil || len(data) > maxRequestBytes {
		return wireGatewayReplyInvalid{}
	}
	return reply(execute(c, data))
}

func handle(c controller, conn net.Conn) {
	defer conn.Close()
	if conn.SetDeadline(time.Now().Add(controlTimeout)) != nil {
		return
	}
	data := control(c, conn).appendUEBA(nil)
	if len(data) <= maxReplyBytes {
		conn.Write(data)
	}
}

func listenControl(path string) (net.Listener, error) {
	lock, err := lockDir(filepath.Dir(path))
	if err != nil {
		return nil, err
	}
	defer lock.Close()
	// Never unlink a live socket, symlink, or non-socket on restart.
	if fi, err := os.Lstat(path); err == nil && fi.Mode()&os.ModeSocket != 0 {
		conn, err := net.DialTimeout("unix", path, controlTimeout)
		if err == nil {
			conn.Close()
			return nil, conflict
		}
		if !errors.Is(err, syscall.ECONNREFUSED) {
			return nil, err
		}
		if err := os.Remove(path); err != nil {
			return nil, err
		}
	}
	ln, err := net.Listen("unix", path)
	if err != nil {
		return nil, err
	}
	if err := os.Chmod(path, 0600); err != nil {
		ln.Close()
		return nil, err
	}
	return ln, nil
}

func serveControl(ctx context.Context, ln net.Listener, c controller) error {
	stop := context.AfterFunc(ctx, func() { ln.Close() })
	defer stop()
	var clients sync.WaitGroup
	defer clients.Wait()
	for {
		conn, err := ln.Accept()
		if err != nil {
			if ctx.Err() != nil {
				return nil
			}
			return err
		}
		clients.Go(func() { handle(c, conn) })
	}
}
