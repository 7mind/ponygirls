package main

import (
	"errors"
	"os"
	"path/filepath"
	"syscall"
)

const privateMode = 0700

func checkPrivateDir(path string) error {
	info, err := os.Lstat(path)
	if err != nil || !info.IsDir() || info.Mode().Perm() != privateMode || int(info.Sys().(*syscall.Stat_t).Uid) != os.Geteuid() {
		return unavailable
	}
	return nil
}

func lockDir(path string) (*os.File, error) {
	if err := os.Mkdir(path, privateMode); err != nil && !errors.Is(err, os.ErrExist) {
		return nil, err
	}
	if err := checkPrivateDir(path); err != nil {
		return nil, err
	}
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	if err := syscall.Flock(int(f.Fd()), syscall.LOCK_EX|syscall.LOCK_NB); err != nil {
		f.Close()
		return nil, err
	}
	return f, nil
}

// A private owner directory is both the persistent enablement record and
// tsnet's entire state. No second database or copy of a key is needed.
type diskRegistry string

func (r diskRegistry) path(id owner) string { return filepath.Join(string(r), string(id)) }

func (r diskRegistry) Enabled() ([]owner, error) {
	files, err := os.ReadDir(string(r))
	if err != nil {
		return nil, err
	}
	var ids []owner
	for _, f := range files {
		id := owner(f.Name())
		if id.valid() {
			if err := checkPrivateDir(r.path(id)); err != nil {
				return nil, err
			}
			ids = append(ids, id)
		}
	}
	return ids, nil
}

func (r diskRegistry) Add(id owner) error    { return os.Mkdir(r.path(id), privateMode) }
func (r diskRegistry) Forget(id owner) error { return os.RemoveAll(r.path(id)) }
