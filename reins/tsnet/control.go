package main

import (
	"bufio"
	"context"
	"encoding/json/v2"
	"errors"
	"net"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"
)

const (
	maxLine        = 8192
	controlTimeout = 10 * time.Second
	keyAlphabet    = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-"
)

type request struct {
	Operation string  `json:"operation"`
	Owner     owner   `json:"owner"`
	AuthKey   *string `json:"authKey"`
}

func execute(c controller, line []byte) (status, error) {
	var r request
	if json.Unmarshal(line, &r, json.RejectUnknownMembers(true)) != nil || !r.Owner.valid() || r.AuthKey == nil {
		return status{}, invalid
	}
	if r.Operation == "connect" {
		tail, ok := strings.CutPrefix(*r.AuthKey, "tskey-auth-")
		if !ok || len(tail) < 1 || len(tail) > 512 || strings.Trim(tail, keyAlphabet) != "" {
			return status{}, invalid
		}
		return c.Connect(r.Owner, *r.AuthKey)
	}
	if *r.AuthKey == "" {
		switch r.Operation {
		case "status":
			return c.Status(r.Owner), nil
		case "disconnect":
			return c.Disconnect(r.Owner)
		}
	}
	return status{}, invalid
}

func handle(c controller, conn net.Conn) {
	defer conn.Close()
	if conn.SetDeadline(time.Now().Add(controlTimeout)) != nil {
		return
	}
	line, err := bufio.NewReaderSize(conn, maxLine+1).ReadSlice('\n')
	var result status
	if err != nil || len(line) > maxLine {
		err = invalid
	} else {
		result, err = execute(c, line)
	}
	var data []byte
	if err == nil {
		data, err = json.Marshal(result)
	} else {
		if err != invalid && err != conflict {
			err = unavailable
		}
		data, err = json.Marshal(struct {
			Error string `json:"error"`
		}{err.Error()})
	}
	if err == nil {
		conn.Write(append(data, '\n'))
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
