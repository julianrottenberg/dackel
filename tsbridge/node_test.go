//go:build tstest

package tsbridge

import (
	"bytes"
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"nodandroid/tsbridge/internal/testlab"

	"tailscale.com/feature/buildfeatures"
	"tailscale.com/net/netmon"
	"tailscale.com/tailcfg"
)

// TestMain sets the process up before the lab's own nodes read their settings.
func TestMain(m *testing.M) {
	quietOnce.Do(quiet)
	os.Exit(m.Run())
}

func startLab(t *testing.T, o testlab.Options) *testlab.Lab {
	t.Helper()
	l, err := testlab.Start(o)
	if err != nil {
		t.Fatalf("testlab: %v", err)
	}
	t.Cleanup(l.Close)
	testControlURL = l.ControlURL()
	t.Cleanup(func() { testControlURL = "" })
	return l
}

func labConfig(t *testing.T, l *testlab.Lab) *settings {
	t.Helper()
	return &settings{
		Config: Config{
			StateDir:    filepath.Join(t.TempDir(), "tailscale"),
			Hostname:    "phone-1a2b",
			AllowedHost: l.GateHost(),
			TimeoutMs:   30000,
		},
		stateKey: bytes.Repeat([]byte{7}, 32),
		authKey:  testlab.AuthKey,
	}
}

// newNode is a node that stops at the end of the test.
func newNode(t *testing.T) *node {
	n := new(node)
	t.Cleanup(n.stop)
	return n
}

func mustStart(t *testing.T, n *node, c *settings) {
	t.Helper()
	if err := n.start(c); err != nil {
		t.Fatalf("start: %v", err)
	}
}

type statusJSON struct {
	BackendState   string
	SelfTags       []string
	SelfStableID   string
	SelfNodeKey    string
	SelfKeyExpiry  string
	MagicDNSSuffix string
	Peers          []struct {
		Name, StableID, OwnerLogin string
		TailscaleIPs, Tags         []string
	}
	InboundRules *[]struct {
		Sources, Ports []string
		Protocols      []int
	}
}

func readStatus(t *testing.T, n *node) (s statusJSON) {
	t.Helper()
	if err := json.Unmarshal([]byte(n.status()), &s); err != nil {
		t.Fatalf("status %q: %v", n.status(), err)
	}
	return s
}

func eventually(t *testing.T, what string, limit time.Duration, f func() bool) {
	t.Helper()
	for end := time.Now().Add(limit); time.Now().Before(end); time.Sleep(50 * time.Millisecond) {
		if f() {
			return
		}
	}
	t.Fatalf("not within %v: %s", limit, what)
}

// getFromGate asks the stub gate for its greeting over the node's own dial.
func getFromGate(l *testlab.Lab, n *node) (string, error) {
	client := &http.Client{
		Timeout: 15 * time.Second,
		Transport: &http.Transport{
			DisableKeepAlives: true,
			TLSClientConfig:   &tls.Config{RootCAs: l.CAPool()},
			DialContext:       func(ctx context.Context, _, _ string) (net.Conn, error) { return n.dialGate(ctx) },
		},
	}
	res, err := client.Get("https://" + l.GateHost() + "/")
	if err != nil {
		return "", err
	}
	defer res.Body.Close()
	body, err := io.ReadAll(res.Body)
	return string(body), err
}

func TestStartWithAuthKey(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	mustStart(t, n, labConfig(t, l))

	s := readStatus(t, n)
	if s.BackendState != "Running" || len(s.SelfTags) != 0 {
		t.Errorf("state %q, tags %v", s.BackendState, s.SelfTags)
	}
	if s.SelfStableID == "" || !strings.HasPrefix(s.SelfNodeKey, "nodekey:") || s.MagicDNSSuffix != testlab.Domain {
		t.Errorf("stable ID %q, node key %q, suffix %q", s.SelfStableID, s.SelfNodeKey, s.MagicDNSSuffix)
	}
	if s.SelfKeyExpiry != "" {
		t.Errorf("key expiry %q, want none", s.SelfKeyExpiry)
	}
	if len(s.Peers) != 1 || s.Peers[0].Name != l.GateHost() || s.Peers[0].StableID != l.GateStableID() ||
		!slices.Equal(s.Peers[0].Tags, []string{testlab.GateTag}) || len(s.Peers[0].TailscaleIPs) == 0 {
		t.Errorf("peers %+v, want the gate alone", s.Peers)
	}
	if s.InboundRules == nil || len(*s.InboundRules) != 0 {
		t.Errorf("inbound rules %+v, want an empty list", s.InboundRules)
	}
	if body, err := getFromGate(l, n); err != nil || body != "nod-gate stub" {
		t.Errorf("gate: %q, %v", body, err)
	}
}

func TestStartNeedsLogin(t *testing.T) {
	l := startLab(t, testlab.Options{RequireLogin: true})
	n := newNode(t)
	c := labConfig(t, l)
	c.authKey = ""
	if err := n.start(c); err != errNeedsLogin {
		t.Fatalf("start = %v, want %v", err, errNeedsLogin)
	}
	login := n.loginURL()
	if u, err := url.Parse(login); err != nil || u.Host == "" {
		t.Fatalf("login URL %q: %v", login, err)
	}
	if _, err := n.dialGate(t.Context()); err == nil {
		t.Error("the node dialled before its sign-in")
	}
	if got, want := n.lockStatus(), `{"known":false,"enabled":false,"nodeSigned":false}`; got != want {
		t.Errorf("lock status before the sign-in: %s", got)
	}
	if !l.CompleteLogin(login) {
		t.Fatal("the control server does not know the login URL")
	}
	eventually(t, "Running after the sign-in", 10*time.Second, func() bool { return readStatus(t, n).BackendState == "Running" })
	if got := n.loginURL(); got != "" {
		t.Errorf("login URL after the sign-in: %q", got)
	}
	if _, err := getFromGate(l, n); err != nil {
		t.Errorf("gate after the sign-in: %v", err)
	}
}

// A refused key must not look like a slow network.
func TestStartWithARefusedAuthKey(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	c := labConfig(t, l)
	c.authKey = "tskey-auth-wrong"
	begin := time.Now()
	if err := n.start(c); err != errNeedsLogin {
		t.Fatalf("start = %v, want %v", err, errNeedsLogin)
	}
	if d := time.Since(begin); d > 10*time.Second {
		t.Errorf("that took %v", d)
	}
	// Tailscale would send it again and again, with pauses of up to 30 s.
	sent := len(l.Registrations())
	if got := n.loginURL(); got != "" {
		t.Errorf("login URL %q, want none", got)
	}
	if got := readStatus(t, n).BackendState; got != "Stopped" {
		t.Errorf("state %q, want the node down", got)
	}
	time.Sleep(time.Second)
	if again := len(l.Registrations()) - sent; again != 0 {
		t.Errorf("the refused key went out %d more times", again)
	}
	mustStart(t, n, labConfig(t, l))
}

// A control server that asks for patience has not refused the key.
func TestStartWithABusyControlServer(t *testing.T) {
	l := startLab(t, testlab.Options{})
	l.SetBusy(2)
	n := newNode(t)
	mustStart(t, n, labConfig(t, l))
}

// Nor has one that does not want the node for another reason.
func TestStartInATailnetThatWantsLogs(t *testing.T) {
	l := startLab(t, testlab.Options{DemandLogs: true})
	n := newNode(t)
	c := labConfig(t, l)
	c.TimeoutMs = 2000
	if err := n.start(c); err != errTimeout {
		t.Errorf("start = %v, want %v", err, errTimeout)
	}
}

// The node starts without tags and still reaches the gate (NET-5).
func TestStartUntaggedDialsGate(t *testing.T) {
	l := startLab(t, testlab.Options{IgnoreTags: true})
	n := newNode(t)
	mustStart(t, n, labConfig(t, l))
	if s := readStatus(t, n); s.BackendState != "Running" || len(s.SelfTags) != 0 {
		t.Errorf("state %q, tags %v", s.BackendState, s.SelfTags)
	}
	if body, err := getFromGate(l, n); err != nil || body != "nod-gate stub" {
		t.Errorf("gate: %q, %v", body, err)
	}
}

func TestStartTimeout(t *testing.T) {
	l := startLab(t, testlab.Options{})
	ln, err := net.Listen("tcp", "127.0.0.1:0") // takes connections and never answers
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	testControlURL = "http://" + ln.Addr().String()
	n := newNode(t)
	c := labConfig(t, l)
	c.TimeoutMs = 1000
	begin := time.Now()
	if err := n.start(c); err != errTimeout {
		t.Fatalf("start = %v, want %v", err, errTimeout)
	}
	if d := time.Since(begin); d > 3*time.Second {
		t.Errorf("that took %v", d)
	}
	testControlURL = l.ControlURL()
	c.TimeoutMs = 30000
	mustStart(t, n, c)
}

func TestStartNoNetwork(t *testing.T) {
	l := startLab(t, testlab.Options{})
	old := findNetwork
	findNetwork = func() error { return errNoNetwork }
	defer func() { findNetwork = old }()
	n := newNode(t)
	c := labConfig(t, l)
	if err := n.start(c); err != errNoNetwork {
		t.Fatalf("start = %v, want %v", err, errNoNetwork)
	}
	if _, err := os.Stat(c.StateDir); !os.IsNotExist(err) {
		t.Errorf("the state folder exists: %v", err)
	}
	findNetwork = old
	mustStart(t, n, c)
}

func TestStartStateUnreadable(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	c := labConfig(t, l)
	mustStart(t, n, c)
	n.stop()
	file := filepath.Join(c.StateDir, stateFile)
	before, err := os.ReadFile(file)
	if err != nil {
		t.Fatal(err)
	}
	right := c.stateKey
	c.stateKey = bytes.Repeat([]byte{8}, 32)
	if err := n.start(c); err != errStateUnreadable {
		t.Fatalf("start = %v, want %v", err, errStateUnreadable)
	}
	if after, err := os.ReadFile(file); err != nil || !bytes.Equal(before, after) {
		t.Errorf("the state file changed: %v", err)
	}
	c.stateKey, c.authKey = right, ""
	mustStart(t, n, c)
}

func TestRestartKeepsIdentity(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	c := labConfig(t, l)
	mustStart(t, n, c)
	first := readStatus(t, n)
	n.stop()
	if s := readStatus(t, n); s.BackendState != "Stopped" || s.InboundRules != nil {
		t.Errorf("after the stop: %+v", s)
	}
	if _, err := n.dialGate(t.Context()); err != errNodeDown {
		t.Errorf("dialGate after the stop = %v", err)
	}
	c.authKey = ""
	mustStart(t, n, c)
	if second := readStatus(t, n); second.SelfStableID != first.SelfStableID || second.SelfNodeKey != first.SelfNodeKey {
		t.Errorf("%s %s became %s %s", first.SelfStableID, first.SelfNodeKey, second.SelfStableID, second.SelfNodeKey)
	}
}

// Start takes what it needs, so Kotlin can overwrite its key right after the call.
func TestTheCallersKeyMayGoAway(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	c := labConfig(t, l)
	mustStart(t, n, c)
	clear(c.stateKey)
	n.networkChanged()
	n.stop()
	c.stateKey, c.authKey = bytes.Repeat([]byte{7}, 32), ""
	mustStart(t, n, c)
}

func TestStartWhileRunningIsRefused(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	mustStart(t, n, labConfig(t, l))
	if err := n.start(labConfig(t, l)); err != errInternal {
		t.Errorf("second start = %v, want %v", err, errInternal)
	}
	if body, err := getFromGate(l, n); err != nil || body != "nod-gate stub" {
		t.Errorf("gate after it: %q, %v", body, err)
	}
}

func TestStopDuringStart(t *testing.T) {
	l := startLab(t, testlab.Options{})
	l.SetMapsOff(true) // the sign-in works, and then nothing more comes
	n := newNode(t)
	c := labConfig(t, l)
	result := make(chan error, 1)
	go func() { result <- n.start(c) }()
	eventually(t, "a registration", 10*time.Second, func() bool { return len(l.Registrations()) >= 2 })
	begin := time.Now()
	n.stop()
	if d := time.Since(begin); d > 10*time.Second {
		t.Errorf("stop took %v", d)
	}
	if err := <-result; err != errInternal {
		t.Errorf("start = %v, want %v", err, errInternal)
	}
	l.SetMapsOff(false)
	mustStart(t, n, c)
}

// A stop that did not wait would leave behind the server that the start is about to make.
func TestStopWaitsForTheStart(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	before := findNetwork
	t.Cleanup(func() { findNetwork = before })
	starting, proceed := make(chan bool), make(chan bool)
	findNetwork = func() error { close(starting); <-proceed; return before() }
	result := make(chan error, 1)
	go func() { result <- n.start(labConfig(t, l)) }()
	<-starting
	stopped := make(chan bool)
	go func() { n.stop(); close(stopped) }()
	select {
	case <-stopped:
		t.Error("stop returned while the start was under way")
	case <-time.After(200 * time.Millisecond):
	}
	close(proceed)
	if err := <-result; err != errInternal {
		t.Errorf("start = %v, want %v", err, errInternal)
	}
	<-stopped
	findNetwork = before
	mustStart(t, n, labConfig(t, l))
}

func TestStopTwiceAndWithoutAStart(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	n.stop()
	n.networkChanged()
	if got := n.loginURL(); got != "" {
		t.Errorf("login URL without a node: %q", got)
	}
	mustStart(t, n, labConfig(t, l))
	done := make(chan struct{})
	for range 2 {
		go func() { n.stop(); done <- struct{}{} }()
	}
	for range 2 {
		<-done
	}
	mustStart(t, n, labConfig(t, l))
}

// Whether an Android network change gives a rebind is spike step 1's question. Here the
// call only has to reach the node's monitor.
func TestNetworkChangedReachesTheMonitor(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	mustStart(t, n, labConfig(t, l))
	heard := make(chan struct{}, 8)
	defer n.run.server.Sys().NetMon.Get().RegisterChangeCallback(func(*netmon.ChangeDelta) { heard <- struct{}{} })()
	n.networkChanged()
	select {
	case <-heard:
	case <-time.After(5 * time.Second):
		t.Fatal("the monitor heard nothing")
	}
	if _, err := getFromGate(l, n); err != nil {
		t.Errorf("gate after it: %v", err)
	}
}

func TestStatusListsPeersAndInboundRules(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	mustStart(t, n, labConfig(t, l))

	for _, name := range []string{"printer", "camera", "television", "atlas"} {
		l.AddPeer(name)
	}
	eventually(t, "the new devices", 5*time.Second, func() bool { return len(readStatus(t, n).Peers) == 5 })
	names := []string{}
	for _, p := range readStatus(t, n).Peers {
		names = append(names, p.Name)
	}
	want := []string{"atlas." + testlab.Domain, "camera." + testlab.Domain, l.GateHost(), "printer." + testlab.Domain, "television." + testlab.Domain}
	if !slices.Equal(names, want) {
		t.Errorf("devices %v, want %v in this order", names, want)
	}
	l.RemovePeers()
	eventually(t, "the devices gone", 5*time.Second, func() bool { return len(readStatus(t, n).Peers) == 1 })

	l.SetInboundRule(true)
	eventually(t, "the inbound rule", 5*time.Second, func() bool {
		r := readStatus(t, n).InboundRules
		return r != nil && len(*r) == 1
	})
	if r := (*readStatus(t, n).InboundRules)[0]; !slices.Equal(r.Sources, []string{"*"}) || !slices.Equal(r.Ports, []string{"*:0-65535"}) {
		t.Errorf("inbound rule %+v", r)
	}
	l.SetInboundRule(false)
	eventually(t, "the inbound rule gone", 5*time.Second, func() bool {
		r := readStatus(t, n).InboundRules
		return r != nil && len(*r) == 0
	})
}

// A rule can also grant a capability without opening any port.
func TestInboundRulesKeepOnlyWhatOpensAPort(t *testing.T) {
	got := inbound([]tailcfg.FilterRule{
		{SrcIPs: []string{"100.64.0.9"}, CapGrant: []tailcfg.CapGrant{{}}},
		{SrcIPs: []string{"100.64.0.9", "100.64.0.8"}, DstPorts: []tailcfg.NetPortRange{
			{IP: "100.64.0.1/32", Ports: tailcfg.PortRange{First: 22, Last: 22}},
			{IP: "fd7a:115c:a1e0::1/128", Ports: tailcfg.PortRange{First: 80, Last: 90}},
		}},
	})
	if len(got) != 1 || !slices.Equal(got[0].Sources, []string{"100.64.0.9", "100.64.0.8"}) ||
		!slices.Equal(got[0].Ports, []string{"100.64.0.1/32:22", "fd7a:115c:a1e0::1/128:80-90"}) {
		t.Errorf("inbound rules %+v", got)
	}
}

// The app asks the owner again when a rule changes (NET-6), so a ping rule must not look
// like one for everything.
func TestInboundRulesNameTheProtocols(t *testing.T) {
	rule := func(protocols ...int) string {
		return toJSON(inbound([]tailcfg.FilterRule{{
			SrcIPs:   []string{"100.64.0.9"},
			DstPorts: []tailcfg.NetPortRange{{IP: "*", Ports: tailcfg.PortRangeAny}},
			IPProto:  protocols,
		}}))
	}
	for got, want := range map[string]string{
		rule():     `[{"sources":["100.64.0.9"],"ports":["*:0-65535"],"protocols":[]}]`,
		rule(1):    `[{"sources":["100.64.0.9"],"ports":["*:0-65535"],"protocols":[1]}]`,
		rule(6, 1): `[{"sources":["100.64.0.9"],"ports":["*:0-65535"],"protocols":[6,1]}]`,
	} {
		if got != want {
			t.Errorf("%s, want %s", got, want)
		}
	}
}

func TestKeyExpiry(t *testing.T) {
	l := startLab(t, testlab.Options{RequireLogin: true})
	n := newNode(t)
	c := labConfig(t, l)
	c.authKey = ""
	if err := n.start(c); err != errNeedsLogin {
		t.Fatal(err)
	}
	l.CompleteLogin(n.loginURL())
	eventually(t, "Running", 10*time.Second, func() bool { return readStatus(t, n).BackendState == "Running" })

	when := time.Now().Add(48 * time.Hour).UTC().Truncate(time.Second)
	if err := l.SetAppKeyExpiry(when); err != nil {
		t.Fatal(err)
	}
	eventually(t, "the expiry date", 5*time.Second, func() bool { return readStatus(t, n).SelfKeyExpiry == when.Format(time.RFC3339) })

	// The key runs out while the app is open.
	if err := l.SetAppKeyExpiry(time.Now().Add(-time.Hour)); err != nil {
		t.Fatal(err)
	}
	eventually(t, "NeedsLogin", 5*time.Second, func() bool { return readStatus(t, n).BackendState == "NeedsLogin" })
	eventually(t, "a login URL", 5*time.Second, func() bool { return n.loginURL() != "" })
	if _, err := n.dialGate(t.Context()); err != errNodeDown {
		t.Errorf("dialGate with an expired key = %v", err)
	}

	// The same at the next start.
	n.stop()
	if err := n.start(c); err != errNeedsLogin {
		t.Fatalf("start with an expired key = %v, want %v", err, errNeedsLogin)
	}
	if n.loginURL() == "" {
		t.Error("no login URL after a start with an expired key")
	}
}

func TestLockStatus(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	if got, want := n.lockStatus(), `{"known":false,"enabled":false,"nodeSigned":false}`; got != want {
		t.Errorf("without a node: %s", got)
	}
	c := labConfig(t, l)
	mustStart(t, n, c)
	if got, want := n.lockStatus(), `{"known":true,"enabled":false,"nodeSigned":false}`; got != want {
		t.Errorf("lock off: %s", got)
	}
	n.stop()

	// The phone joins a tailnet that is locked already.
	if err := l.LockOn(t.Context()); err != nil {
		t.Fatalf("LockOn: %v", err)
	}
	c = labConfig(t, l)
	c.Hostname = "phone-3c4d"
	mustStart(t, n, c)
	if got, want := n.lockStatus(), `{"known":true,"enabled":true,"nodeSigned":false}`; got != want {
		t.Errorf("lock on, not signed: %s", got)
	}
	if err := l.SignApp(t.Context()); err != nil {
		t.Fatalf("SignApp: %v", err)
	}
	eventually(t, "the signature", 10*time.Second, func() bool {
		return n.lockStatus() == `{"known":true,"enabled":true,"nodeSigned":true}`
	})
	if _, err := getFromGate(l, n); err != nil {
		t.Errorf("gate after the signature: %v", err)
	}
}

// signedOut tells whether a logout is among the requests.
func signedOut(requests []tailcfg.RegisterRequest) bool {
	return slices.ContainsFunc(requests, func(r tailcfg.RegisterRequest) bool {
		return !r.Expiry.IsZero() && r.Expiry.Before(time.Now())
	})
}

func TestLogout(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	if err := n.logout(1000); err != errInternal {
		t.Errorf("logout without a node = %v, want %v", err, errInternal)
	}
	c := labConfig(t, l)
	mustStart(t, n, c)
	before := len(l.Registrations())
	if err := n.logout(5000); err != nil {
		t.Fatalf("logout: %v", err)
	}
	if !signedOut(l.Registrations()[before:]) {
		t.Error("the control server saw no logout")
	}
	if _, err := os.Stat(c.StateDir); !os.IsNotExist(err) {
		t.Errorf("the state folder is still there: %v", err)
	}
	if s := readStatus(t, n); s.BackendState != "Stopped" {
		t.Errorf("state after the logout: %s", s.BackendState)
	}
	mustStart(t, n, c)
}

// Without a network the sign-out cannot tell Tailscale, but the phone forgets the node.
func TestLogoutOfflineStillWipes(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	c := labConfig(t, l)
	mustStart(t, n, c)
	l.SetSignInsOff(true)
	begin := time.Now()
	if err := n.logout(1000); err != errTimeout {
		t.Errorf("logout = %v, want %v", err, errTimeout)
	}
	if d := time.Since(begin); d > 10*time.Second {
		t.Errorf("that took %v", d)
	}
	if _, err := os.Stat(c.StateDir); !os.IsNotExist(err) {
		t.Errorf("the state folder is still there: %v", err)
	}
}

// The start has no node yet that could sign out. It must not bring one up afterwards.
func TestLogoutDuringAStart(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	c := labConfig(t, l)
	mustStart(t, n, c)
	n.stop()

	before := findNetwork
	t.Cleanup(func() { findNetwork = before })
	starting, proceed := make(chan bool), make(chan bool)
	findNetwork = func() error { close(starting); <-proceed; return before() }
	started, loggedOut := make(chan error, 1), make(chan error, 1)
	go func() { started <- n.start(c) }()
	<-starting
	go func() { loggedOut <- n.logout(10000) }()
	select {
	case err := <-loggedOut:
		close(proceed)
		t.Fatalf("logout = %v while the start was under way, start = %v", err, <-started)
	case <-time.After(200 * time.Millisecond):
	}
	registered := len(l.Registrations())
	close(proceed)
	if err := <-loggedOut; err != nil {
		t.Errorf("logout = %v", err)
	}
	if err := <-started; err != errInternal && err != nil {
		t.Errorf("start = %v", err)
	}
	if !signedOut(l.Registrations()[registered:]) {
		t.Error("the control server saw no logout")
	}
	if s := readStatus(t, n); s.BackendState != "Stopped" {
		t.Errorf("state after the logout: %s", s.BackendState)
	}
	if _, err := os.Stat(c.StateDir); !os.IsNotExist(err) {
		t.Errorf("the state folder is still there: %v", err)
	}
}

// A start can wait for minutes. The sign-out does not wait for its end.
func TestLogoutDuringAStartThatWaits(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	c := labConfig(t, l)
	mustStart(t, n, c)
	n.stop()

	l.SetMapsOff(true) // the sign-in works, and then nothing more comes
	before := len(l.Registrations())
	started := make(chan error, 1)
	go func() { started <- n.start(c) }()
	eventually(t, "the sign-in", 10*time.Second, func() bool { return len(l.Registrations()) > before })
	begin := time.Now()
	if err := n.logout(5000); err != nil {
		t.Errorf("logout = %v", err)
	}
	if d := time.Since(begin); d > 4*time.Second {
		t.Errorf("that took %v", d)
	}
	if !signedOut(l.Registrations()[before:]) {
		t.Error("the control server saw no logout")
	}
	if err := <-started; err != errInternal {
		t.Errorf("start = %v, want %v", err, errInternal)
	}
}

// Every other message before the sign-in counts as a refused key, so these have to be the
// texts that the vendored Tailscale uses.
func TestWhatIsNotTheKey(t *testing.T) {
	sources := ""
	for _, name := range []string{"control/controlclient/direct.go", "ipn/ipnlocal/local.go"} {
		text, err := os.ReadFile("vendor/tailscale.com/" + name)
		if err != nil {
			t.Fatal(err)
		}
		sources += string(text)
	}
	for _, message := range notTheKey {
		if !strings.Contains(sources, `"`+message) {
			t.Errorf("Tailscale has no message that begins with %q", message)
		}
		if refuses(message + "; and more") {
			t.Errorf("%q counts as a refused key", message)
		}
	}
	if !refuses("invalid authkey") {
		t.Error("a refused key does not count as one")
	}
}

// The control server may have taken the node in without the phone knowing it yet.
func TestLogoutDuringASignIn(t *testing.T) {
	l := startLab(t, testlab.Options{})
	l.SetSignInsOff(true)
	n := newNode(t)
	c := labConfig(t, l)
	before := len(l.Registrations())
	started := make(chan error, 1)
	go func() { started <- n.start(c) }()
	eventually(t, "the sign-in request", 10*time.Second, func() bool { return len(l.Registrations()) > before })
	if err := n.logout(5000); err != errInternal {
		t.Errorf("logout = %v, want %v", err, errInternal)
	}
	if _, err := os.Stat(c.StateDir); !os.IsNotExist(err) {
		t.Errorf("the state folder is still there: %v", err)
	}
	if err := <-started; err != errInternal {
		t.Errorf("start = %v, want %v", err, errInternal)
	}
}

// The same when the start never gets as far as a node.
func TestLogoutDuringAStartThatFails(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	c := labConfig(t, l)
	mustStart(t, n, c)
	n.stop()

	before := findNetwork
	t.Cleanup(func() { findNetwork = before })
	starting, proceed := make(chan bool), make(chan bool)
	goOn := sync.OnceFunc(func() { close(proceed) })
	defer goOn() // also when the test fails before its turn
	findNetwork = func() error { close(starting); <-proceed; return errNoNetwork }
	started, loggedOut := make(chan error, 1), make(chan error, 1)
	go func() { started <- n.start(c) }()
	<-starting
	go func() { loggedOut <- n.logout(10000) }()
	eventually(t, "the logout", 5*time.Second, func() bool {
		n.mu.Lock()
		defer n.mu.Unlock()
		return n.leaving
	})
	goOn()
	if err := <-started; err != errNoNetwork {
		t.Errorf("start = %v, want %v", err, errNoNetwork)
	}
	if err := <-loggedOut; err != errInternal {
		t.Errorf("logout = %v, want %v", err, errInternal)
	}
	if _, err := os.Stat(c.StateDir); !os.IsNotExist(err) {
		t.Errorf("the state folder is still there: %v", err)
	}
}

// A node that started during a sign-out would lose its state folder while it runs.
func TestNoStartDuringALogout(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	c := labConfig(t, l)
	mustStart(t, n, c)
	l.SetSignInsOff(true)
	loggedOut := make(chan error, 1)
	asked := len(l.Registrations())
	go func() { loggedOut <- n.logout(3000) }()
	eventually(t, "the logout request", 3*time.Second, func() bool { return len(l.Registrations()) > asked })
	if err := n.start(c); err != errInternal {
		t.Errorf("start during the logout = %v, want %v", err, errInternal)
	}
	if err := n.logout(1000); err != errInternal {
		t.Errorf("second logout = %v, want %v", err, errInternal)
	}
	select {
	case err := <-loggedOut:
		t.Fatalf("logout = %v, too early for this test", err)
	default:
	}
	n.stop()
	// The node is gone now, and the sign-out still has the folder to delete.
	if err := n.start(c); err != errInternal {
		t.Errorf("start after the stop = %v, want %v", err, errInternal)
	}
	<-loggedOut
	if _, err := os.Stat(c.StateDir); !os.IsNotExist(err) {
		t.Errorf("the state folder is still there: %v", err)
	}
	l.SetSignInsOff(false)
	mustStart(t, n, c)
}

// What the control server learns about the phone (NET-3, PRV-1).
func TestQuietNode(t *testing.T) {
	l := startLab(t, testlab.Options{})
	n := newNode(t)
	mustStart(t, n, labConfig(t, l))
	var h *tailcfg.Hostinfo
	eventually(t, "a Hostinfo", 5*time.Second, func() bool { h = l.AppHostinfo(); return h != nil && h.NetInfo != nil })
	if h.OSVersion != "android" || h.DeviceModel != "phone" {
		t.Errorf("OS version %q, model %q", h.OSVersion, h.DeviceModel)
	}
	if strings.Trim(h.BackendLogID, "0") != "" || !h.NoLogsNoSupport {
		t.Errorf("log ID %q, NoLogsNoSupport %v", h.BackendLogID, h.NoLogsNoSupport)
	}
	// The one service says that this version could answer DNS for an exit node's users. Every
	// client reports it. The server behind it is not in the build (TestFeaturesLeftOut).
	for _, s := range h.Services {
		if s.Proto != tailcfg.PeerAPIDNS {
			t.Errorf("service %+v", s)
		}
	}
	if len(h.RoutableIPs) != 0 {
		t.Errorf("routes %v", h.RoutableIPs)
	}
	shown, _ := json.Marshal(h)
	t.Logf("%s", shown)
	if name, err := os.Hostname(); err == nil && bytes.Contains(shown, []byte(name)) {
		t.Errorf("the machine's name %s is in it", name)
	}
}

// A feature that a later Tailscale brings along has to be left out or listed here.
func TestOmitTagsNameEveryOtherFeature(t *testing.T) {
	kept := []string{
		"androidbin", "androiddns", "debug", "dns", "gro", "health", "ipnbus", "nattraversal", "netstack",
		"tailnetlock", "udptransport",
		"cli", // has no such tag, and is out unless a build asks for it
	}
	data, err := os.ReadFile("omit-tags.txt")
	if err != nil {
		t.Fatal(err)
	}
	var want []string
	files, _ := filepath.Glob("vendor/tailscale.com/feature/buildfeatures/feature_*_enabled.go")
	for _, f := range files {
		name := strings.TrimSuffix(strings.TrimPrefix(filepath.Base(f), "feature_"), "_enabled.go")
		if !slices.Contains(kept, name) {
			want = append(want, "ts_omit_"+name)
		}
	}
	got := strings.Split(strings.TrimSpace(string(data)), ",")
	slices.Sort(got)
	slices.Sort(want)
	if !slices.Equal(got, want) || len(files) < 80 {
		t.Errorf("of %d features, omit-tags.txt leaves out\n%v\nwant\n%v", len(files), got, want)
	}
}

// Holds for the builds that count, those with the tags of omit-tags.txt.
func TestFeaturesLeftOut(t *testing.T) {
	if buildfeatures.HasLogTail && buildfeatures.HasPortMapper && buildfeatures.HasSSH {
		t.Skip("built without omit-tags.txt")
	}
	for name, has := range map[string]bool{
		"logtail": buildfeatures.HasLogTail, "portmapper": buildfeatures.HasPortMapper, "c2n": buildfeatures.HasC2N,
		"ssh": buildfeatures.HasSSH, "serve": buildfeatures.HasServe, "peerapiserver": buildfeatures.HasPeerAPIServer,
		"oauthkey": buildfeatures.HasOAuthKey, "identityfederation": buildfeatures.HasIdentityFederation,
		"captiveportal": buildfeatures.HasCaptivePortal, "useproxy": buildfeatures.HasUseProxy,
		"clientupdate": buildfeatures.HasClientUpdate, "webclient": buildfeatures.HasWebClient,
		"taildrop": buildfeatures.HasTaildrop, "netlog": buildfeatures.HasNetLog,
	} {
		if has {
			t.Errorf("%s is in this build", name)
		}
	}
}

// On Android, everything on stderr lands in the system log, and the sign-in URL with it.
func TestNothingIsLogged(t *testing.T) {
	const child = "NOD_SILENT_RUN" // quiet would remove a name that begins with TS
	if os.Getenv(child) != "" {
		silentRun()
	}
	cmd := exec.Command(os.Args[0], "-test.run=^TestNothingIsLogged$")
	cmd.Env = append(os.Environ(), child+"=1")
	out, err := cmd.CombinedOutput()
	if err != nil {
		t.Fatalf("%v\n%s", err, out)
	}
	if len(out) != 0 {
		t.Errorf("it wrote:\n%s", out)
	}
}

// silentRun signs in, uses the gate, stops, and leaves before the test framework writes.
func silentRun() {
	err := func() error {
		l, err := testlab.Start(testlab.Options{RequireLogin: true})
		if err != nil {
			return err
		}
		defer l.Close()
		testControlURL = l.ControlURL()
		dir, err := os.MkdirTemp("", "tsbridge-silent-")
		if err != nil {
			return err
		}
		defer os.RemoveAll(dir)
		n := new(node)
		defer n.stop()
		err = n.start(&settings{
			Config: Config{
				StateDir: dir, Hostname: "phone-1a2b",
				AllowedHost: l.GateHost(), TimeoutMs: 30000,
			},
			stateKey: make([]byte, 32),
		})
		if err != errNeedsLogin {
			return errors.Join(errors.New("start"), err)
		}
		time.Sleep(6 * time.Second) // tsnet repeats the sign-in URL every 5 s
		l.CompleteLogin(n.loginURL())
		for range 100 {
			if _, err = getFromGate(l, n); err == nil {
				n.networkChanged()
				return nil
			}
			time.Sleep(100 * time.Millisecond)
		}
		return err
	}()
	if err != nil {
		println(err.Error())
		os.Exit(1)
	}
	os.Exit(0)
}
