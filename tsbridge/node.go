package tsbridge

import (
	"cmp"
	"context"
	"errors"
	"net"
	"net/netip"
	"os"
	"slices"
	"strings"
	"sync"
	"time"

	"tailscale.com/client/local"
	"tailscale.com/ipn"
	"tailscale.com/tailcfg"
	"tailscale.com/tsnet"
)

const (
	// dialTimeout ends a dial to a gate that does not answer. Without it, a dial that
	// began before the gate's address changed would wait for minutes.
	dialTimeout = 10 * time.Second
	// queryTimeout is for questions to the node itself, which need no network.
	queryTimeout = 5 * time.Second
	// nodAppTag is the tag that the owner can choose for the phone's node.
	nodAppTag = "tag:nod-app"
)

// errKeyRefused is needs-login for the caller. The node goes down: as long as it runs,
// Tailscale sends the refused key again, and it offers no sign-in page.
var errKeyRefused = errors.New("tsbridge: the control server refused the auth key")

// notTheKey begins the messages of Tailscale that come before the sign-in and do not mean
// that the control server refused it: one wants the node to ask again later, the other says
// that waitUntilUp read too slowly.
var notTheKey = []string{"node registration rate limited", "IPN bus consumer fell behind"}

// What dialGate returns besides errNodeDown. The proxy turns them into its answers.
var (
	errNodeDown    = errors.New("tsbridge: the node is not running")
	errNoGate      = errors.New("tsbridge: the gate is not among the node's peers")
	errPeerChanged = errors.New("tsbridge: another node has the gate's name")
)

// node is the one Tailscale node of the process, up or down.
type node struct {
	dialLimit time.Duration // dialTimeout, unless a test sets it

	mu           sync.Mutex
	run          *run // nil while the node is down
	leaving      bool // a logout is under way, which deletes the state at its end
	lastTagError string
}

// run is one life of the node, from a start to its stop.
type run struct {
	stateDir    string
	allowedHost string
	hasAuthKey  bool

	cancel    context.CancelFunc // ends a start that still waits
	hasServer chan struct{}      // closed when server and lc are set
	started   chan struct{}      // closed when start has returned

	// Both are set once, under node.mu, when the server has started.
	server *tsnet.Server
	lc     *local.Client

	closeOnce sync.Once

	mu       sync.Mutex
	pin      tailcfg.StableNodeID // the gate's node (NET-8), empty before enrollment
	tagError string
}

func (n *node) start(c *settings) error {
	if err := c.check(); err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(c.TimeoutMs)*time.Millisecond)
	defer cancel()
	r := &run{
		stateDir:    c.StateDir,
		allowedHost: c.AllowedHost,
		hasAuthKey:  c.authKey != "",
		cancel:      cancel,
		hasServer:   make(chan struct{}),
		started:     make(chan struct{}),
		pin:         tailcfg.StableNodeID(c.GateStableID),
	}
	n.mu.Lock()
	if n.run != nil || n.leaving {
		n.mu.Unlock()
		return errInternal
	}
	n.run = r
	n.lastTagError = ""
	n.mu.Unlock()
	defer close(r.started)

	err := n.up(ctx, r, c)
	if err == errTagsRefused {
		r.mu.Lock()
		complaint := r.tagError
		r.mu.Unlock()
		n.mu.Lock()
		n.lastTagError = complaint
		n.mu.Unlock()
	}
	switch err {
	case nil, errNeedsLogin:
		return err
	case errKeyRefused:
		err = errNeedsLogin
	}
	n.close(r)
	return err
}

// up does the work of start, in NET-2's order.
func (n *node) up(ctx context.Context, r *run, c *settings) error {
	quietOnce.Do(quiet)
	if err := findNetwork(); err != nil {
		return err
	}
	if err := os.MkdirAll(c.StateDir, 0o700); err != nil {
		return errInternal
	}
	state, err := openStore(c.StateDir, c.stateKey)
	if err != nil {
		return err
	}
	// A tsnet.Server starts once and keeps its first error, so each start makes a new one.
	s := newServer(c, state)
	err = s.Start()
	lc, _ := s.LocalClient()
	n.mu.Lock()
	r.server, r.lc = s, lc
	n.mu.Unlock()
	close(r.hasServer)
	if err != nil {
		return errInternal
	}
	if err := r.waitUntilUp(ctx); ctx.Err() == context.DeadlineExceeded {
		return errTimeout
	} else if ctx.Err() != nil {
		return errInternal
	} else {
		return err
	}
}

func newServer(c *settings, state ipn.StateStore) *tsnet.Server {
	return &tsnet.Server{
		Dir:           c.StateDir,
		Store:         state,
		Hostname:      c.Hostname,
		AuthKey:       c.authKey,
		ControlURL:    controlURL(),
		Logf:          backendLogf(),
		AdvertiseTags: tagsForNod(c.TagForNod),
		// Left empty, tsnet prints to Go's logger, the sign-in URL among other things.
		UserLogf: func(string, ...any) {},
	}
}

func tagsForNod(tagForNod bool) []string {
	if !tagForNod {
		return nil
	}
	return []string{nodAppTag}
}

func tagRefused(complaint string) bool {
	text := strings.ToLower(complaint)
	return strings.Contains(text, "requested tags") &&
		strings.Contains(text, "are invalid or not permitted")
}

// waitUntilUp returns when the node runs, or waits for something only the owner can do.
func (r *run) waitUntilUp(ctx context.Context) error {
	bus, err := r.lc.WatchIPNBus(ctx, ipn.NotifyInitialState)
	if err != nil {
		return errInternal
	}
	defer bus.Close()
	// tsnet asks for a sign-in when it starts without a valid key. A key that turns out to
	// have expired once the control server answers is left to us.
	asked := false
	// What the backend complains about after the sign-in is not the auth key.
	signedIn := false
	for {
		event, err := bus.Next()
		if err != nil {
			return errInternal
		}
		if event.LoginFinished != nil {
			signedIn = true
		}
		if event.ErrMessage != nil && tagRefused(*event.ErrMessage) {
			r.mu.Lock()
			r.tagError = *event.ErrMessage
			r.mu.Unlock()
			return errTagsRefused
		}
		if event.ErrMessage != nil && r.hasAuthKey && !signedIn && refuses(*event.ErrMessage) {
			return errKeyRefused
		}
		status, err := r.lc.StatusWithoutPeers(ctx)
		if err != nil {
			return errInternal
		}
		switch status.BackendState {
		case ipn.Running.String():
			return nil
		case ipn.NeedsLogin.String():
			if status.AuthURL != "" {
				return errNeedsLogin
			}
			if status.HaveNodeKey && !r.hasAuthKey && !asked {
				asked = true
				if r.lc.StartLoginInteractive(ctx) != nil {
					return errInternal
				}
			}
		}
	}
}

func refuses(complaint string) bool {
	return !slices.ContainsFunc(notTheKey, func(other string) bool { return strings.HasPrefix(complaint, other) })
}

// close takes the run's server down and then makes room for the next start.
func (n *node) close(r *run) {
	r.closeOnce.Do(func() {
		if r.server != nil {
			r.server.Close()
		}
	})
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.run == r {
		n.run = nil
	}
}

func (n *node) stop() {
	n.mu.Lock()
	r := n.run
	n.mu.Unlock()
	if r == nil {
		return
	}
	r.cancel()
	<-r.started
	n.close(r)
}

func (n *node) logout(timeoutMs int) error {
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutMs)*time.Millisecond)
	defer cancel()
	n.mu.Lock()
	r := n.run
	if r == nil || n.leaving {
		n.mu.Unlock()
		return errInternal
	}
	n.leaving = true
	n.mu.Unlock()
	defer func() {
		n.mu.Lock()
		defer n.mu.Unlock()
		n.leaving = false
	}()

	// A start that has just begun has no server yet, and perhaps never gets one.
	select {
	case <-r.hasServer:
	case <-r.started:
	case <-ctx.Done():
	}
	err := errInternal
	if n.current() != nil {
		// Without a node key, Tailscale's Logout does nothing and reports no error. But a
		// sign-in may be under way, and then the tailnet keeps the node.
		if status, e := r.lc.StatusWithoutPeers(ctx); e == nil && status.HaveNodeKey {
			err = r.lc.Logout(ctx)
		}
	}
	n.stop()
	switch {
	case os.RemoveAll(r.stateDir) != nil:
		return errInternal
	case err == nil:
		return nil
	case ctx.Err() != nil:
		return errTimeout
	default:
		return errInternal
	}
}

func (n *node) networkChanged() {
	if r := n.current(); r != nil {
		r.server.Sys().NetMon.Get().InjectEvent()
	}
}

// current is the current run once its server has started, or nil.
func (n *node) current() *run {
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.run == nil || n.run.lc == nil {
		return nil
	}
	return n.run
}

// gateHost is the gate's name while the node is up, or empty.
func (n *node) gateHost() string {
	if r := n.current(); r != nil {
		return r.allowedHost
	}
	return ""
}

func (n *node) pinGate(stableID string) error {
	r := n.current()
	if r == nil || stableID == "" {
		return errInternal
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.pin != "" && r.pin != tailcfg.StableNodeID(stableID) {
		return errInternal
	}
	r.pin = tailcfg.StableNodeID(stableID)
	return nil
}

// dialGate opens a connection to the gate's port, through the node and to no other peer.
func (n *node) dialGate(ctx context.Context) (net.Conn, error) {
	r := n.current()
	if r == nil {
		return nil, errNodeDown
	}
	ctx, cancel := context.WithTimeout(ctx, cmp.Or(n.dialLimit, dialTimeout))
	defer cancel()
	addr, err := r.gateAddr(ctx)
	if err != nil {
		return nil, err
	}
	// Server.Dial would use the phone's own network for an address that has just left the
	// tailnet. This dials inside the tailnet or fails (NET-11).
	conn, err := r.server.Sys().Dialer.Get().NetstackDialTCP(ctx, netip.AddrPortFrom(addr, gatePort))
	if err != nil {
		return nil, err
	}
	// The address could have moved to another node in between.
	now, err := r.gateAddr(ctx)
	if err == nil && now != addr {
		err = errNoGate // the pinned node has moved, which is no reason for an alarm
	}
	if err != nil {
		conn.Close()
		return nil, err
	}
	return conn, nil
}

// gateAddr is the Tailscale address of the node behind the gate's name, if it is the
// pinned one (NET-8).
func (r *run) gateAddr(ctx context.Context) (netip.Addr, error) {
	status, err := r.lc.Status(ctx)
	if err != nil || status.BackendState != ipn.Running.String() {
		return netip.Addr{}, errNodeDown
	}
	r.mu.Lock()
	pin := r.pin
	r.mu.Unlock()
	for _, peer := range status.Peer {
		if strings.TrimSuffix(peer.DNSName, ".") != r.allowedHost {
			continue
		}
		if pin != "" && peer.ID != pin {
			return netip.Addr{}, errPeerChanged
		}
		if len(peer.TailscaleIPs) == 0 {
			return netip.Addr{}, errNoGate
		}
		return peer.TailscaleIPs[0], nil
	}
	return netip.Addr{}, errNoGate
}
