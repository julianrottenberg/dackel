// Package testlab is a Tailscale network on one machine for tests: a control server, a
// DERP relay, a STUN server and a stub gate, without any outside connection.
//
// The control server applies the owner's policy for a tailnet:
// the app's node sees the gate and nothing else, and no node may open a
// connection to the app.
package testlab

import (
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"maps"
	"net"
	"net/http"
	"net/netip"
	"os"
	"slices"
	"strconv"
	"sync"
	"time"

	"tailscale.com/derp/derpserver"
	"tailscale.com/ipn"
	"tailscale.com/net/netaddr"
	"tailscale.com/net/stun"
	"tailscale.com/tailcfg"
	"tailscale.com/tailcfg/nodecap"
	"tailscale.com/tka"
	"tailscale.com/tsnet"
	"tailscale.com/tstest/integration/testcontrol"
	"tailscale.com/types/key"
	"tailscale.com/types/logger"
	"tailscale.com/util/mak"
)

const (
	// Domain is the made-up tailnet's MagicDNS name.
	Domain = "tail-example.ts.net"
	// AppTag and GateTag are the tags of section 16's test setup.
	AppTag  = "tag:nod-app-test"
	GateTag = "tag:nod-gate-test"
	// AuthKey is the one auth key the control server takes, unless Options.RequireLogin.
	AuthKey = "tskey-auth-example"
	// GatePort is where the stub gate serves HTTPS.
	GatePort = 443
)

// Options for Start. The zero value is a lab on 127.0.0.1 with free ports.
type Options struct {
	// IP is the address the servers listen on and the nodes reach them under.
	IP string
	// Ports for the servers, 0 for any free one.
	ControlPort, DERPPort, STUNPort int
	// GateName is the gate's host name in the tailnet, "gate" if empty.
	GateName string
	// RequireLogin makes every new node sign in through a browser. CompleteLogin stands
	// in for the browser. Without it, nodes need AuthKey.
	RequireLogin bool
	// IgnoreTags makes the control server hand out no tags.
	IgnoreTags bool
	// DemandLogs is a tailnet that wants the app's node to send its logs to Tailscale.
	DemandLogs bool
	// GateHandler answers at the gate. Nil is StubHandler.
	GateHandler http.Handler
	// Logf gets the servers' logs. Nil drops them.
	Logf func(format string, args ...any)
}

// Lab is a running network.
type Lab struct {
	opts    Options
	control *testcontrol.Server
	ca      *authority
	cleanup []func()

	mu          sync.Mutex
	changed     chan struct{} // closed and replaced when what the nodes may see changes
	retired     map[tailcfg.StableNodeID]bool
	extraPeers  []string
	inbound     bool
	gateShut    bool
	gateMoving  bool
	noMaps      bool
	noSignIns   bool
	busy        int
	addresses   map[tailcfg.StableNodeID]netip.Addr
	requests    []tailcfg.RegisterRequest
	hostinfo    map[key.NodePublic]*tailcfg.Hostinfo
	gate        *tsnet.Server
	gateServer  *http.Server
	gateTempDir string
}

// Start brings up the network and waits until the gate answers in it.
func Start(o Options) (_ *Lab, err error) {
	if o.IP == "" {
		o.IP = "127.0.0.1"
	}
	if o.GateName == "" {
		o.GateName = "gate"
	}
	if o.GateHandler == nil {
		o.GateHandler = StubHandler()
	}
	if o.Logf == nil {
		o.Logf = logger.Discard
	}
	l := &Lab{
		opts:      o,
		changed:   make(chan struct{}),
		retired:   map[tailcfg.StableNodeID]bool{},
		addresses: map[tailcfg.StableNodeID]netip.Addr{},
		hostinfo:  map[key.NodePublic]*tailcfg.Hostinfo{},
	}
	defer func() {
		if err != nil {
			l.Close()
		}
	}()
	if l.ca, err = newAuthority(); err != nil {
		return nil, err
	}
	derpMap, err := l.startRelay()
	if err != nil {
		return nil, fmt.Errorf("relay: %w", err)
	}
	ln, err := net.Listen("tcp", net.JoinHostPort(o.IP, strconv.Itoa(o.ControlPort)))
	if err != nil {
		return nil, fmt.Errorf("control: %w", err)
	}
	l.control = &testcontrol.Server{
		Logf:            o.Logf,
		DERPMap:         derpMap,
		RequireAuth:     o.RequireLogin,
		MagicDNSDomain:  Domain,
		DNSConfig:       &tailcfg.DNSConfig{Proxied: true, Domains: []string{Domain}},
		AllOnline:       true,
		CollectServices: "false",
		ExplicitBaseURL: "http://" + ln.Addr().String(),
		DefaultNodeCapabilities: &tailcfg.NodeCapMap{
			nodecap.TailnetLock: nil,
		},
		MaybeRejectRequest: l.watchRequest,
		AltMapStream:       l.serveMap,
	}
	if !o.RequireLogin {
		l.control.RequireAuthKey = AuthKey
	}
	if !o.IgnoreTags {
		l.control.TagOwners = map[string][]string{AppTag: nil, GateTag: nil}
	}
	controlServer := &http.Server{Handler: l.control}
	go controlServer.Serve(ln)
	l.cleanup = append(l.cleanup, func() { controlServer.Close() })
	if err := l.startGate(); err != nil {
		return nil, fmt.Errorf("gate: %w", err)
	}
	return l, nil
}

// Close stops everything.
func (l *Lab) Close() {
	l.stopGate()
	for _, f := range slices.Backward(l.cleanup) {
		f()
	}
	l.cleanup = nil
}

// ControlURL is the control server's address.
func (l *Lab) ControlURL() string { return l.control.ExplicitBaseURL }

// GateHost is the gate's MagicDNS name.
func (l *Lab) GateHost() string { return l.opts.GateName + "." + Domain }

// CAPEM is the certificate of the authority that signs the gate's certificate.
func (l *Lab) CAPEM() []byte { return l.ca.pem }

// CAPool holds that certificate alone.
func (l *Lab) CAPool() *x509.CertPool {
	pool := x509.NewCertPool()
	pool.AppendCertsFromPEM(l.ca.pem)
	return pool
}

// GateStableID is the stable ID of the gate's node.
func (l *Lab) GateStableID() string {
	if n := l.gateNode(); n != nil {
		return string(n.StableID)
	}
	return ""
}

// CompleteLogin does what the owner does in the browser.
func (l *Lab) CompleteLogin(authURL string) bool { return l.control.CompleteAuth(authURL) }

// AddPeer shows the app one more device.
func (l *Lab) AddPeer(name string) {
	l.change(func() { l.extraPeers = append(l.extraPeers, name) })
}

// RemovePeers takes the devices of AddPeer away again.
func (l *Lab) RemovePeers() { l.change(func() { l.extraPeers = nil }) }

// SetInboundRule turns a rule on or off that lets every device connect to the app.
func (l *Lab) SetInboundRule(on bool) { l.change(func() { l.inbound = on }) }

// SetGateShut makes the tailnet drop what the app sends to the gate, without an answer.
func (l *Lab) SetGateShut(shut bool) { l.change(func() { l.gateShut = shut }) }

// SetMapsOff makes the control server stop answering the nodes that start from now on.
func (l *Lab) SetMapsOff(off bool) { l.change(func() { l.noMaps = off }) }

// SetSignInsOff makes the control server leave every sign-in and sign-out unanswered.
func (l *Lab) SetSignInsOff(off bool) { l.change(func() { l.noSignIns = off }) }

// SetBusy makes the control server turn the next registrations away for a second each, as
// Tailscale's does when too many come at once.
func (l *Lab) SetBusy(registrations int) { l.change(func() { l.busy = registrations }) }

// SetAppKeyExpiry sets when the app's node key expires.
func (l *Lab) SetAppKeyExpiry(when time.Time) error {
	n := l.appNode()
	if n == nil {
		return errors.New("testlab: no app node")
	}
	n.KeyExpiry = when
	l.control.UpdateNode(n)
	l.change(func() {})
	return nil
}

// MoveGate gives the gate's node another Tailscale address.
func (l *Lab) MoveGate() (netip.Addr, error) {
	n := l.gateNode()
	if n == nil {
		return netip.Addr{}, errors.New("testlab: no gate node")
	}
	addr := netaddr.IPv4(100, 100, 100, byte(10+len(l.addresses)))
	l.change(func() { l.addresses[n.StableID] = addr })
	return addr, nil
}

// SetGateMoving gives the gate a new first address in the app's view, while the old one
// still leads to it.
func (l *Lab) SetGateMoving(moving bool) { l.change(func() { l.gateMoving = moving }) }

// RestartGate stops the gate and starts it again, under the same node or a new one.
func (l *Lab) RestartGate(sameIdentity bool) error {
	dir := l.gateTempDir
	old := l.gateNode()
	l.stopGateServer()
	if !sameIdentity {
		os.RemoveAll(dir)
		l.gateTempDir = ""
		if old != nil {
			l.change(func() { l.retired[old.StableID] = true })
		}
	}
	return l.startGate()
}

// LockOn turns Tailnet Lock on with the gate as its trusted device. It signs the nodes
// that exist. One that joins later has to wait for SignApp.
func (l *Lab) LockOn(ctx context.Context) error {
	lc, err := l.gate.LocalClient()
	if err != nil {
		return err
	}
	status, err := lc.TailnetLockStatus(ctx)
	if err != nil {
		return err
	}
	trusted := []tka.Key{{Kind: tka.Key25519, Public: status.PublicKey.Verifier(), Votes: 2}}
	secret := tka.DisablementKDF(bytes.Repeat([]byte{0xa5}, 32))
	if _, err := lc.TailnetLockInit(ctx, trusted, [][]byte{secret}, nil); err != nil {
		return err
	}
	l.change(func() {})
	return nil
}

// SignApp signs the app's node key, as the owner does with `tailscale lock sign`.
func (l *Lab) SignApp(ctx context.Context) error {
	n := l.appNode()
	if n == nil {
		return errors.New("testlab: no app node")
	}
	lc, err := l.gate.LocalClient()
	if err != nil {
		return err
	}
	if err := lc.TailnetLockSign(ctx, n.Key, nil); err != nil {
		return err
	}
	l.change(func() {})
	return nil
}

// Registrations lists every registration request so far, logouts included.
func (l *Lab) Registrations() []tailcfg.RegisterRequest {
	l.mu.Lock()
	defer l.mu.Unlock()
	return slices.Clone(l.requests)
}

// AppHostinfo is the last description the app's node gave of itself.
func (l *Lab) AppHostinfo() *tailcfg.Hostinfo {
	n := l.appNode()
	if n == nil {
		return nil
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.hostinfo[n.Key].Clone()
}

func (l *Lab) change(f func()) {
	l.mu.Lock()
	defer l.mu.Unlock()
	f()
	close(l.changed)
	l.changed = make(chan struct{})
}

// newest returns the last node that matches, so a node that registered again wins.
func (l *Lab) newest(match func(*tailcfg.Node) bool) (found *tailcfg.Node) {
	if l.control == nil {
		return nil
	}
	nodes := l.control.AllNodes()
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, n := range nodes {
		if !l.retired[n.StableID] && match(n) && (found == nil || n.ID > found.ID) {
			found = n
		}
	}
	return found
}

func (l *Lab) gateNode() *tailcfg.Node {
	return l.newest(func(n *tailcfg.Node) bool { return n.Hostinfo.Hostname() == l.opts.GateName })
}

func (l *Lab) appNode() *tailcfg.Node {
	return l.newest(func(n *tailcfg.Node) bool { return n.Hostinfo.Hostname() != l.opts.GateName })
}

// startRelay follows integration.RunDERPAndSTUN, which needs a testing.TB.
func (l *Lab) startRelay() (*tailcfg.DERPMap, error) {
	derp := derpserver.New(key.NewNode(), l.opts.Logf)
	l.cleanup = append(l.cleanup, func() { derp.Close() })
	cert, err := l.ca.issue(l.opts.IP)
	if err != nil {
		return nil, err
	}
	ln, err := net.Listen("tcp", net.JoinHostPort(l.opts.IP, strconv.Itoa(l.opts.DERPPort)))
	if err != nil {
		return nil, err
	}
	server := &http.Server{
		Handler:      derpserver.Handler(derp),
		TLSConfig:    &tls.Config{Certificates: []tls.Certificate{cert}},
		TLSNextProto: map[string]func(*http.Server, *tls.Conn, http.Handler){}, // no HTTP/2
		ErrorLog:     logger.StdLogger(l.opts.Logf),
	}
	go server.ServeTLS(ln, "", "")
	l.cleanup = append(l.cleanup, func() { server.Close() })

	udp, err := net.ListenPacket("udp4", net.JoinHostPort(l.opts.IP, strconv.Itoa(l.opts.STUNPort)))
	if err != nil {
		return nil, err
	}
	l.cleanup = append(l.cleanup, func() { udp.Close() })
	go serveSTUN(udp.(*net.UDPConn))

	return &tailcfg.DERPMap{Regions: map[tailcfg.DERPRegionID]*tailcfg.DERPRegion{1: {
		RegionID:   1,
		RegionCode: "test",
		Nodes: []*tailcfg.DERPNode{{
			Name:             "t1",
			RegionID:         1,
			HostName:         l.opts.IP,
			IPv4:             l.opts.IP,
			IPv6:             "none",
			STUNPort:         udp.LocalAddr().(*net.UDPAddr).Port,
			DERPPort:         ln.Addr().(*net.TCPAddr).Port,
			InsecureForTests: true,
			STUNTestIP:       l.opts.IP,
		}},
	}}}, nil
}

func serveSTUN(conn *net.UDPConn) {
	buf := make([]byte, 64<<10)
	for {
		n, from, err := conn.ReadFromUDPAddrPort(buf)
		if errors.Is(err, net.ErrClosed) {
			return
		}
		if err != nil {
			continue
		}
		if id, err := stun.ParseBindingRequest(buf[:n]); err == nil {
			conn.WriteToUDPAddrPort(stun.Response(id, from), from)
		}
	}
}

func (l *Lab) startGate() error {
	if l.gateTempDir == "" {
		dir, err := os.MkdirTemp("", "testlab-gate-")
		if err != nil {
			return err
		}
		l.gateTempDir = dir
	}
	l.gate = &tsnet.Server{
		Dir:           l.gateTempDir,
		Hostname:      l.opts.GateName,
		ControlURL:    l.ControlURL(),
		AdvertiseTags: []string{GateTag},
		UserLogf:      l.opts.Logf,
		Logf:          l.opts.Logf,
	}
	if !l.opts.RequireLogin {
		l.gate.AuthKey = AuthKey
	}
	if err := l.gate.Start(); err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	if err := l.waitForGate(ctx); err != nil {
		return err
	}
	cert, err := l.ca.issue(l.GateHost())
	if err != nil {
		return err
	}
	ln, err := l.gate.Listen("tcp", ":"+strconv.Itoa(GatePort))
	if err != nil {
		return err
	}
	l.gateServer = &http.Server{
		Handler: l.opts.GateHandler,
		TLSConfig: &tls.Config{
			Certificates: []tls.Certificate{cert},
			ClientAuth:   tls.RequestClientCert,
			MinVersion:   tls.VersionTLS13,
		},
		ErrorLog: logger.StdLogger(l.opts.Logf),
	}
	go l.gateServer.ServeTLS(ln, "", "")
	return nil
}

// waitForGate signs the gate in, if it has to, and waits until it runs.
func (l *Lab) waitForGate(ctx context.Context) error {
	lc, err := l.gate.LocalClient()
	if err != nil {
		return err
	}
	for {
		status, err := lc.StatusWithoutPeers(ctx)
		if err != nil {
			return err
		}
		if status.BackendState == ipn.Running.String() {
			return nil
		}
		if status.AuthURL != "" {
			l.CompleteLogin(status.AuthURL)
		}
		select {
		case <-ctx.Done():
			return fmt.Errorf("the gate's node is %s: %w", status.BackendState, ctx.Err())
		case <-time.After(20 * time.Millisecond):
		}
	}
}

func (l *Lab) stopGateServer() {
	if l.gateServer != nil {
		l.gateServer.Close()
		l.gateServer = nil
	}
	if l.gate != nil {
		l.gate.Close()
		l.gate = nil
	}
}

func (l *Lab) stopGate() {
	l.stopGateServer()
	if l.gateTempDir != "" {
		os.RemoveAll(l.gateTempDir)
		l.gateTempDir = ""
	}
}

// watchRequest records registrations before the control server answers them.
//
// testcontrol asks for the auth key at every registration. Tailscale takes it once, so a
// node that is known gets the key added here.
func (l *Lab) watchRequest(r *http.Request) (status int, retryAfter, msg string) {
	if r.URL.Path != "/machine/register" {
		return 0, "", ""
	}
	body, err := io.ReadAll(r.Body)
	if err != nil {
		return http.StatusBadRequest, "", "unreadable"
	}
	r.Body = io.NopCloser(bytes.NewReader(body))
	var req tailcfg.RegisterRequest
	if json.Unmarshal(body, &req) != nil {
		return 0, "", ""
	}
	l.mu.Lock()
	l.requests = append(l.requests, req)
	off, busy := l.noSignIns, l.busy > 0
	if busy {
		l.busy--
	}
	l.mu.Unlock()
	if busy {
		return http.StatusTooManyRequests, "1", "busy"
	}
	if off {
		<-r.Context().Done()
		return http.StatusServiceUnavailable, "", "off"
	}
	if req.Auth == nil && l.control.Node(req.NodeKey) != nil {
		req.Auth = &tailcfg.RegisterResponseAuth{AuthKey: AuthKey}
		if body, err = json.Marshal(req); err != nil {
			return http.StatusInternalServerError, "", "unwritable"
		}
		r.Body = io.NopCloser(bytes.NewReader(body))
		r.ContentLength = int64(len(body))
	}
	return 0, "", ""
}

// serveMap answers a node's map request and keeps the answer current.
func (l *Lab) serveMap(ctx context.Context, w testcontrol.MapStreamWriter, req *tailcfg.MapRequest) {
	if !req.Stream {
		l.updateNode(req)
		w.SendMapMessage(&tailcfg.MapResponse{})
		return
	}
	l.mu.Lock()
	off := l.noMaps
	l.mu.Unlock()
	if off {
		<-ctx.Done()
		return
	}
	for {
		l.mu.Lock()
		changed := l.changed
		l.mu.Unlock()
		res, err := l.control.MapResponse(req)
		if err != nil || res == nil {
			return
		}
		l.applyPolicy(res)
		if w.SendMapMessage(res) != nil {
			return
		}
		select {
		case <-ctx.Done():
			return
		case <-changed:
		case <-time.After(30 * time.Second):
		}
	}
}

// updateNode stores what a node says about itself. The other nodes hear of it.
func (l *Lab) updateNode(req *tailcfg.MapRequest) {
	n := l.control.Node(req.NodeKey)
	if n == nil || req.ReadOnly {
		return
	}
	n.Endpoints = req.Endpoints
	n.DiscoKey = req.DiscoKey
	n.Cap = req.Version
	if req.Hostinfo != nil {
		n.Hostinfo = req.Hostinfo.View()
		if req.Hostinfo.NetInfo != nil && req.Hostinfo.NetInfo.PreferredDERP != 0 {
			n.HomeDERP = req.Hostinfo.NetInfo.PreferredDERP
		}
	}
	l.control.UpdateNode(n)
	l.change(func() {
		if req.Hostinfo != nil {
			l.hostinfo[req.NodeKey] = req.Hostinfo
		}
	})
}

// applyPolicy turns testcontrol's answer, in which everything reaches everything, into
// what the owner's policy gives the node.
func (l *Lab) applyPolicy(res *tailcfg.MapResponse) {
	l.mu.Lock()
	defer l.mu.Unlock()
	move := func(n *tailcfg.Node) {
		if a, ok := l.addresses[n.StableID]; ok {
			n.Addresses = []netip.Prefix{netip.PrefixFrom(a, a.BitLen())}
			n.AllowedIPs = n.Addresses
		}
	}
	isGate := func(n *tailcfg.Node) bool { return n.Hostinfo.Hostname() == l.opts.GateName }
	selfIsGate := isGate(res.Node)
	move(res.Node)
	res.Peers = slices.DeleteFunc(res.Peers, func(n *tailcfg.Node) bool {
		return l.retired[n.StableID] || isGate(n) == selfIsGate
	})
	for _, n := range res.Peers {
		move(n)
		if l.gateMoving && isGate(n) {
			to := netip.PrefixFrom(netaddr.IPv4(100, 100, 101, 1), 32)
			n.Addresses = append([]netip.Prefix{to}, n.Addresses...)
			n.AllowedIPs = n.Addresses
		}
	}

	var rules []tailcfg.FilterRule
	switch {
	case selfIsGate && !l.gateShut:
		rules = []tailcfg.FilterRule{{
			SrcIPs:   []string{"*"},
			DstPorts: []tailcfg.NetPortRange{{IP: "*", Ports: tailcfg.PortRange{First: GatePort, Last: GatePort}}},
		}}
	case l.inbound:
		rules = slices.Clone(tailcfg.FilterAllowAll)
	}
	// An empty PacketFilter would not be sent, and the node would keep the old one.
	res.PacketFilter = nil
	res.PacketFilters = map[string][]tailcfg.FilterRule{"*": nil}
	if rules != nil {
		res.PacketFilters["base"] = rules
	}
	if !selfIsGate {
		if l.opts.DemandLogs {
			res.Node.CapMap = maps.Clone(res.Node.CapMap)
			mak.Set(&res.Node.CapMap, nodecap.DataPlaneAuditLogs, nil)
		}
		for i, name := range l.extraPeers {
			res.Peers = append(res.Peers, extraPeer(i, name, res.Node))
		}
	}
}

// extraPeer is a device that exists only in the app's view of the tailnet.
func extraPeer(i int, name string, self *tailcfg.Node) *tailcfg.Node {
	addr := netaddr.IPv4(100, 101, 0, byte(i+1))
	return &tailcfg.Node{
		ID:                tailcfg.NodeID(1000 + i),
		StableID:          tailcfg.StableNodeID(fmt.Sprintf("EXTRA%d", i)),
		Name:              name + "." + Domain + ".",
		User:              self.User,
		Key:               extraKey(i),
		Machine:           key.NewMachine().Public(),
		DiscoKey:          key.NewDisco().Public(),
		Addresses:         []netip.Prefix{netip.PrefixFrom(addr, 32)},
		AllowedIPs:        []netip.Prefix{netip.PrefixFrom(addr, 32)},
		Hostinfo:          (&tailcfg.Hostinfo{Hostname: name}).View(),
		MachineAuthorized: true,
	}
}

var (
	extraKeysMu sync.Mutex
	extraKeys   = map[int]key.NodePublic{}
)

// extraKey gives a made-up device the same node key in every answer.
func extraKey(i int) key.NodePublic {
	extraKeysMu.Lock()
	defer extraKeysMu.Unlock()
	if _, ok := extraKeys[i]; !ok {
		extraKeys[i] = key.NewNode().Public()
	}
	return extraKeys[i]
}
