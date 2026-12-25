package main

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"sync"
	"syscall"
	"time"
)

const (
	keyPrefix  = "phone_"
	maxDevices = 20

	// Requests under way at the same time. The app needs a handful: the live stream, a search over all
	// chats, an upload. Without a limit one lost phone could use up the service's memory.
	maxOpenEach = 24
	maxOpenAll  = 72
)

var (
	errTooMany = errors.New("too many devices, revoke one first")
	keyForm    = regexp.MustCompile(`^` + keyPrefix + `[A-Za-z0-9_-]{43}$`)
)

// device is one phone. The file holds the hash of its key, never the key.
type device struct {
	ID    string    `json:"id"`
	Name  string    `json:"name"`
	Hash  string    `json:"keySha256"`
	Added time.Time `json:"added"`
}

// store is the device file. The service and the command line both change it, under a lock on a file
// beside it, and the service reads it again for every request, so a revoked key ends at once.
type store struct {
	dir  string
	mu   sync.Mutex
	next int
	open map[int]openRequest
}

type openRequest struct {
	device string
	cancel context.CancelFunc
}

func newStore(dir string) *store { return &store{dir: dir, open: map[int]openRequest{}} }

func (s *store) file() string { return filepath.Join(s.dir, "devices.json") }

func (s *store) devices() ([]device, error) {
	raw, err := os.ReadFile(s.file())
	if errors.Is(err, fs.ErrNotExist) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	var out []device
	return out, json.Unmarshal(raw, &out)
}

func (s *store) change(edit func([]device) ([]device, error)) error {
	lock, err := os.OpenFile(filepath.Join(s.dir, "lock"), os.O_CREATE|os.O_RDWR, 0o600)
	if err != nil {
		return err
	}
	defer lock.Close()
	if err := syscall.Flock(int(lock.Fd()), syscall.LOCK_EX); err != nil {
		return err
	}
	devices, err := s.devices()
	if err != nil {
		return err
	}
	if devices, err = edit(devices); err != nil {
		return err
	}
	raw, err := json.MarshalIndent(devices, "", "  ")
	if err != nil {
		return err
	}
	return s.replace(s.file(), raw)
}

// replace writes a file of the state folder so that a reader sees the old one or the new one.
func (s *store) replace(path string, raw []byte) error {
	fresh, err := os.CreateTemp(s.dir, "new-*")
	if err != nil {
		return err
	}
	defer os.Remove(fresh.Name())
	_, err = fresh.Write(raw)
	if err = errors.Join(err, fresh.Sync(), fresh.Close()); err != nil {
		return err
	}
	return os.Rename(fresh.Name(), path)
}

// add makes a device and gives its key. The key is not kept.
func (s *store) add(name string, now time.Time) (device, string, error) {
	key := keyPrefix + base64.RawURLEncoding.EncodeToString(random(32))
	d := device{ID: hex.EncodeToString(random(8)), Name: name, Hash: hash(key), Added: now.UTC().Truncate(time.Second)}
	return d, key, s.change(func(all []device) ([]device, error) {
		if len(all) >= maxDevices {
			return nil, errTooMany
		}
		if slices.ContainsFunc(all, func(o device) bool { return o.ID == d.ID }) {
			return nil, errors.New("the new id is taken")
		}
		return append(all, d), nil
	})
}

func (s *store) remove(id string) (found bool, err error) {
	err = s.change(func(all []device) ([]device, error) {
		kept := slices.DeleteFunc(all, func(d device) bool { return d.ID == id })
		found = len(kept) < len(all)
		return kept, nil
	})
	return found, err
}

func (s *store) byKey(key string) (device, bool, error) {
	if !keyForm.MatchString(key) {
		return device{}, false, nil
	}
	devices, err := s.devices()
	if err != nil {
		return device{}, false, err
	}
	have := hash(key)
	for _, d := range devices {
		if subtle.ConstantTimeCompare([]byte(d.Hash), []byte(have)) == 1 {
			return d, true, nil
		}
	}
	return device{}, false, nil
}

// watch gives a context that ends with the request, or when closeRevoked finds that the device is gone.
// It says no when too many requests are under way.
func (s *store) watch(ctx context.Context, id string) (context.Context, func(), bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	mine := 0
	for _, o := range s.open {
		if o.device == id {
			mine++
		}
	}
	if mine >= maxOpenEach || len(s.open) >= maxOpenAll {
		return nil, nil, false
	}
	ctx, cancel := context.WithCancel(ctx)
	s.next++
	n := s.next
	s.open[n] = openRequest{id, cancel}
	return ctx, func() {
		cancel()
		s.mu.Lock()
		defer s.mu.Unlock()
		delete(s.open, n)
	}, true
}

// closeRevoked ends the streams of devices that are no longer in the file. A file that cannot be
// read ends all of them.
func (s *store) closeRevoked() {
	devices, _ := s.devices()
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, o := range s.open {
		if !slices.ContainsFunc(devices, func(d device) bool { return d.ID == o.device }) {
			o.cancel()
		}
	}
}

func hash(key string) string {
	sum := sha256.Sum256([]byte(key))
	return hex.EncodeToString(sum[:])
}

func random(n int) []byte {
	b := make([]byte, n)
	rand.Read(b) // never fails: it ends the program instead
	return b
}
