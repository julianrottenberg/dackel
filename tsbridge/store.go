package tsbridge

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"encoding/json"
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"sync"

	"tailscale.com/ipn"
)

const (
	stateFile  = "node-state.bin"
	tempPrefix = ".node-state-"
	// The first byte of the file. Another layout gets another number.
	stateVersion = 1
)

// What the file is, bound into its authentication tag.
var stateContext = []byte("nod-tsbridge-state-v1")

// store keeps the node's keys in one encrypted file (NET-4): the version byte, a random
// 12-byte nonce, then AES-256-GCM over a JSON object of state id to value.
type store struct {
	dir  string
	aead cipher.AEAD

	mu     sync.Mutex
	values map[ipn.StateKey][]byte
}

// openStore reads the state in dir. Without a file the store is empty. A file that does
// not decrypt is errStateUnreadable, never an empty store: the node would otherwise
// register again under a new identity without anyone noticing.
func openStore(dir string, key []byte) (*store, error) {
	if len(key) != stateKeySize {
		return nil, errInternal
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, errInternal
	}
	aead, err := cipher.NewGCM(block)
	if err != nil {
		return nil, errInternal
	}
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, errInternal
	}
	// What a process left that died while it wrote.
	leftovers, _ := filepath.Glob(filepath.Join(dir, tempPrefix+"*"))
	for _, path := range leftovers {
		os.Remove(path)
	}

	s := &store{dir: dir, aead: aead, values: map[ipn.StateKey][]byte{}}
	data, err := os.ReadFile(filepath.Join(dir, stateFile))
	if errors.Is(err, fs.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return nil, errInternal
	}
	if len(data) < 1+aead.NonceSize() || data[0] != stateVersion {
		return nil, errStateUnreadable
	}
	nonce, sealed := data[1:1+aead.NonceSize()], data[1+aead.NonceSize():]
	plain, err := aead.Open(nil, nonce, sealed, stateContext)
	if err != nil {
		return nil, errStateUnreadable
	}
	defer clear(plain)
	if err := json.Unmarshal(plain, &s.values); err != nil || s.values == nil {
		return nil, errStateUnreadable
	}
	return s, nil
}

// ReadState implements ipn.StateStore.
func (s *store) ReadState(id ipn.StateKey) ([]byte, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	v, ok := s.values[id]
	if !ok {
		return nil, ipn.ErrStateNotExist
	}
	return append([]byte{}, v...), nil
}

// WriteState implements ipn.StateStore. A nil value deletes the id. When the file cannot
// be replaced, the old value stays, in memory as on disk.
func (s *store) WriteState(id ipn.StateKey, value []byte) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	old, had := s.values[id]
	if value == nil {
		delete(s.values, id)
	} else {
		s.values[id] = append([]byte{}, value...)
	}
	if err := s.save(); err != nil {
		if had {
			s.values[id] = old
		} else {
			delete(s.values, id)
		}
		return err
	}
	// Without this, the old state could be back after a power cut.
	folder, err := os.Open(s.dir)
	if err != nil {
		return err
	}
	defer folder.Close()
	return folder.Sync()
}

// save replaces the file in one step, so a crash leaves the old state or the new one.
func (s *store) save() error {
	plain, err := json.Marshal(s.values)
	if err != nil {
		return err
	}
	defer clear(plain)
	nonce := make([]byte, s.aead.NonceSize())
	rand.Read(nonce) // never fails: Go stops the process instead
	var out bytes.Buffer
	out.WriteByte(stateVersion)
	out.Write(nonce)
	out.Write(s.aead.Seal(nil, nonce, plain, stateContext))

	// os.CreateTemp makes the file with mode 0600.
	f, err := os.CreateTemp(s.dir, tempPrefix+"*")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name()) // after the rename there is nothing left to remove
	_, err = f.Write(out.Bytes())
	if err == nil {
		err = f.Sync()
	}
	if closeErr := f.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		return err
	}
	return os.Rename(f.Name(), filepath.Join(s.dir, stateFile))
}
