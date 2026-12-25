package tsbridge

import (
	"path/filepath"
	"regexp"
)

// Config is what Start needs besides the two secrets (NET-2). Those are arguments of Start:
// for a field here, gobind makes a getter in Kotlin and prints the value in toString().
type Config struct {
	// StateDir holds the node's state. It lies inside the app's noBackupFilesDir.
	StateDir string
	// Hostname is the node's name in the tailnet.
	Hostname string
	// AllowedHost is the gate, the only place the proxy connects to, on gatePort.
	AllowedHost string
	// GateStableID is the gate's node, as recorded at enrollment (NET-8). Empty before that.
	GateStableID string
	// TimeoutMs limits how long Start waits for the node to run.
	TimeoutMs int
	// TagForNod asks Tailscale for tag:nod-app. The tailnet policy must allow the tag
	// before sign-in succeeds. When false the node starts untagged.
	TagForNod bool
}

// NewConfig returns an empty Config for Kotlin to fill.
func NewConfig() *Config { return new(Config) }

// settings are the arguments of Start.
type settings struct {
	Config
	stateKey []byte
	authKey  string
}

const (
	stateKeySize = 32
	// gatePort is the one port NET-9 allows.
	gatePort = 443
)

var (
	hostnamePattern = regexp.MustCompile(`^[a-z0-9-]{1,63}$`)
	// <node>.<tailnet>.ts.net, the form of every MagicDNS name.
	gatePattern = regexp.MustCompile(`^[a-z0-9-]{1,63}\.[a-z0-9-]{1,63}\.ts\.net$`)
)

func (c *settings) check() error {
	ok := filepath.IsAbs(c.StateDir) && filepath.Clean(c.StateDir) == c.StateDir &&
		len(c.stateKey) == stateKeySize &&
		hostnamePattern.MatchString(c.Hostname) &&
		gatePattern.MatchString(c.AllowedHost) &&
		c.TimeoutMs >= 1000 && c.TimeoutMs <= 120000
	if !ok {
		return errInternal
	}
	return nil
}
