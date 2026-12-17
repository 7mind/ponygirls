package main

import (
	"os"
	"path/filepath"
	"testing"
)

func TestDiskRegistry(t *testing.T)  { registryContract(t, diskRegistry(t.TempDir())) }
func TestDiskLifecycle(t *testing.T) { lifecycleContract(t, diskRegistry(t.TempDir())) }

func TestPrivateDirectories(t *testing.T) {
	root := filepath.Join(t.TempDir(), "state")
	lock, err := lockDir(root)
	if err != nil {
		t.Fatal(err)
	}
	defer lock.Close()
	if other, err := lockDir(root); err == nil {
		other.Close()
		t.Fatal("concurrent use of the state root")
	}
	r := diskRegistry(root)
	a, b := testOwner("a"), testOwner("b")
	if r.Add(a) != nil || r.Add(b) != nil {
		t.Fatal("creating node directories")
	}
	for _, id := range []owner{a, b} {
		dir := filepath.Join(root, string(id))
		if fi, err := os.Lstat(dir); err != nil || !fi.IsDir() || fi.Mode().Perm() != 0700 {
			t.Fatalf("not an isolated directory: %v, %v", fi, err)
		}
		if err := os.WriteFile(filepath.Join(dir, "state"), []byte(id), 0600); err != nil {
			t.Fatal(err)
		}
	}
	if err := r.Forget(a); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(r.path(a)); !os.IsNotExist(err) {
		t.Fatal("disconnected node state retained")
	}
	if contents, err := os.ReadFile(filepath.Join(r.path(b), "state")); err != nil || owner(contents) != b {
		t.Fatal("other owner state not preserved")
	}
	if err := os.Chmod(r.path(b), 0755); err != nil {
		t.Fatal(err)
	}
	if _, err := r.Enabled(); err == nil {
		t.Fatal("accepted exposed node directory")
	}
	if err := os.Chmod(r.path(b), 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(r.path(b), r.path(a)); err != nil {
		t.Fatal(err)
	}
	if _, err := r.Enabled(); err == nil {
		t.Fatal("followed owner symlink")
	}
}
