package tsbridge

import (
	"bytes"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"testing"

	"tailscale.com/ipn"
)

func testKey(b byte) []byte { return bytes.Repeat([]byte{b}, 32) }

func mustOpen(t *testing.T, dir string, key []byte) *store {
	t.Helper()
	s, err := openStore(dir, key)
	if err != nil {
		t.Fatalf("openStore: %v", err)
	}
	return s
}

func mustWrite(t *testing.T, s *store, id ipn.StateKey, v []byte) {
	t.Helper()
	if err := s.WriteState(id, v); err != nil {
		t.Fatalf("WriteState(%q): %v", id, err)
	}
}

func wantState(t *testing.T, s *store, id ipn.StateKey, want []byte) {
	t.Helper()
	got, err := s.ReadState(id)
	if err != nil || !bytes.Equal(got, want) {
		t.Errorf("ReadState(%q) = %q, %v, want %q", id, got, err, want)
	}
}

func TestStoreRoundTrip(t *testing.T) {
	dir := t.TempDir()
	s := mustOpen(t, dir, testKey(1))
	if _, err := s.ReadState("a"); !errors.Is(err, ipn.ErrStateNotExist) {
		t.Errorf("ReadState of a missing id: %v, want %v", err, ipn.ErrStateNotExist)
	}
	mustWrite(t, s, "a", []byte("one"))
	mustWrite(t, s, "b", []byte{0, 255, 10})
	mustWrite(t, s, "empty", []byte{})

	s = mustOpen(t, dir, testKey(1))
	wantState(t, s, "a", []byte("one"))
	wantState(t, s, "b", []byte{0, 255, 10})
	wantState(t, s, "empty", []byte{})

	mustWrite(t, s, "a", nil)
	for _, s := range []*store{s, mustOpen(t, dir, testKey(1))} {
		if _, err := s.ReadState("a"); !errors.Is(err, ipn.ErrStateNotExist) {
			t.Errorf("ReadState of a deleted id: %v, want %v", err, ipn.ErrStateNotExist)
		}
		wantState(t, s, "b", []byte{0, 255, 10})
	}
}

// The caller keeps the slices it passes and gets.
func TestStoreCopiesValues(t *testing.T) {
	s := mustOpen(t, t.TempDir(), testKey(1))
	v := []byte("one")
	mustWrite(t, s, "a", v)
	v[0] = 'X'
	wantState(t, s, "a", []byte("one"))
	got, _ := s.ReadState("a")
	got[0] = 'Y'
	wantState(t, s, "a", []byte("one"))
}

func TestStoreHoldsNoPlaintext(t *testing.T) {
	dir := t.TempDir()
	s := mustOpen(t, dir, testKey(1))
	mustWrite(t, s, "_machinekey", []byte("privkey:SECRETSECRET"))
	files := 0
	err := filepath.WalkDir(dir, func(path string, d fs.DirEntry, err error) error {
		if err != nil || d.IsDir() {
			return err
		}
		files++
		data, err := os.ReadFile(path)
		for _, secret := range []string{"SECRET", "_machinekey", "privkey", "U0VDUkVU" /* base64 of SECRET */, string(testKey(1))} {
			if bytes.Contains(data, []byte(secret)) {
				t.Errorf("%s holds %q", path, secret)
			}
		}
		return err
	})
	if err != nil || files != 1 {
		t.Errorf("%d files, %v, want 1", files, err)
	}
}

func TestStoreWrongKey(t *testing.T) {
	dir := t.TempDir()
	mustWrite(t, mustOpen(t, dir, testKey(1)), "a", []byte("one"))
	before, _ := os.ReadFile(filepath.Join(dir, stateFile))
	if _, err := openStore(dir, testKey(2)); err != errStateUnreadable {
		t.Errorf("openStore with another key: %v, want %v", err, errStateUnreadable)
	}
	after, _ := os.ReadFile(filepath.Join(dir, stateFile))
	if !bytes.Equal(before, after) {
		t.Error("a failed open changed the file")
	}
	wantState(t, mustOpen(t, dir, testKey(1)), "a", []byte("one"))
}

func TestStoreRejectsEveryChangedByte(t *testing.T) {
	dir := t.TempDir()
	mustWrite(t, mustOpen(t, dir, testKey(1)), "a", []byte("one"))
	path := filepath.Join(dir, stateFile)
	good, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	try := func(what string, data []byte) {
		if err := os.WriteFile(path, data, 0o600); err != nil {
			t.Fatal(err)
		}
		if _, err := openStore(dir, testKey(1)); err != errStateUnreadable {
			t.Errorf("%s: %v, want %v", what, err, errStateUnreadable)
		}
	}
	for i := range good {
		bad := bytes.Clone(good)
		bad[i] ^= 1
		try(fmt.Sprintf("byte %d changed", i), bad)
	}
	for n := range good {
		try(fmt.Sprintf("cut to %d bytes", n), good[:n])
	}
	try("one byte more", append(bytes.Clone(good), 0))
}

// A process that dies while it writes leaves a temporary file beside the state.
func TestStoreKeepsOldStateWhenAWriteIsCutShort(t *testing.T) {
	dir := t.TempDir()
	mustWrite(t, mustOpen(t, dir, testKey(1)), "a", []byte("one"))
	good, _ := os.ReadFile(filepath.Join(dir, stateFile))
	for _, left := range []string{tempPrefix + "123", tempPrefix + "456"} {
		if err := os.WriteFile(filepath.Join(dir, left), good[:len(good)/2], 0o600); err != nil {
			t.Fatal(err)
		}
	}
	wantState(t, mustOpen(t, dir, testKey(1)), "a", []byte("one"))
	left, _ := filepath.Glob(filepath.Join(dir, "*"))
	if len(left) != 1 {
		t.Errorf("files after an open: %v, want only the state", left)
	}
}

func TestStoreReportsAFailedWrite(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "state")
	s := mustOpen(t, dir, testKey(1))
	mustWrite(t, s, "a", []byte("one"))
	if err := os.RemoveAll(dir); err != nil {
		t.Fatal(err)
	}
	if err := s.WriteState("a", []byte("two")); err == nil {
		t.Error("WriteState without its folder: nil")
	}
	if err := s.WriteState("b", []byte("new")); err == nil {
		t.Error("WriteState without its folder: nil")
	}
	// What a read returns is what was last saved.
	wantState(t, s, "a", []byte("one"))
	if _, err := s.ReadState("b"); !errors.Is(err, ipn.ErrStateNotExist) {
		t.Errorf("ReadState of an id that was never saved: %v, want %v", err, ipn.ErrStateNotExist)
	}
}

func TestStoreNeverReusesANonce(t *testing.T) {
	dir := t.TempDir()
	s := mustOpen(t, dir, testKey(1))
	seen := map[string]bool{}
	for range 1000 {
		mustWrite(t, s, "a", []byte("same"))
		data, _ := os.ReadFile(filepath.Join(dir, stateFile))
		seen[string(data[1:13])] = true
	}
	if len(seen) != 1000 {
		t.Errorf("%d different nonces in 1000 writes", len(seen))
	}
}

func TestStoreFileMode(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "new")
	mustWrite(t, mustOpen(t, dir, testKey(1)), "a", []byte("one"))
	for path, want := range map[string]fs.FileMode{dir: 0o700, filepath.Join(dir, stateFile): 0o600} {
		info, err := os.Stat(path)
		if err != nil || info.Mode().Perm() != want {
			t.Errorf("%s: %v, %v, want %v", path, info.Mode().Perm(), err, want)
		}
	}
}

// Kotlin overwrites its key as soon as Start returns (NET-4).
func TestStoreCopiesItsKey(t *testing.T) {
	dir := t.TempDir()
	key := testKey(1)
	s := mustOpen(t, dir, key)
	clear(key)
	mustWrite(t, s, "a", []byte("one"))
	wantState(t, mustOpen(t, dir, testKey(1)), "a", []byte("one"))
}
