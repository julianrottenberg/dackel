//go:build tstest

package tsbridge

import (
	"bufio"
	"context"
	"crypto/tls"
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/textproto"
	"net/url"
	"strings"
	"testing"
	"time"

	"nodandroid/tsbridge/internal/testlab"
)

func newBridge(t *testing.T) *bridge {
	b := makeBridge()
	t.Cleanup(func() { b.node.stop(); b.proxy.close() })
	return b
}

// startBridge is a bridge whose node runs in a lab.
func startBridge(t *testing.T) (*testlab.Lab, *bridge, *settings) {
	t.Helper()
	l, b := startLab(t, testlab.Options{}), newBridge(t)
	c := labConfig(t, l)
	mustStart(t, &b.node, c)
	return l, b, c
}

// connect sends one request to the proxy and returns the status code of the answer, or 0
// when the proxy closes without one. The connection is open only after a 200.
func connect(t *testing.T, b *bridge, method, target, user, credential string) (int, net.Conn) {
	t.Helper()
	conn := dialProxy(t, b)
	request := fmt.Sprintf("%s %s HTTP/1.1\r\nHost: %s\r\n", method, target, target)
	if user != "" {
		request += "Proxy-Authorization: Basic " + base64.StdEncoding.EncodeToString([]byte(user+":"+credential)) + "\r\n"
	}
	io.WriteString(conn, request+"\r\n")
	return readAnswer(t, conn), conn
}

func dialProxy(t *testing.T, b *bridge) net.Conn {
	t.Helper()
	conn, err := net.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", b.proxy.endpoint()))
	if err != nil {
		t.Fatalf("proxy: %v", err)
	}
	t.Cleanup(func() { conn.Close() })
	conn.SetDeadline(time.Now().Add(15 * time.Second))
	return conn
}

func readAnswer(t *testing.T, conn net.Conn) int {
	t.Helper()
	res, err := http.ReadResponse(bufio.NewReaderSize(conn, 16), &http.Request{Method: "CONNECT"})
	if err != nil {
		return 0
	}
	return res.StatusCode
}

func gateTarget(l *testlab.Lab) string { return l.GateHost() + ":443" }

// tunnel opens an authenticated one.
func tunnel(t *testing.T, l *testlab.Lab, b *bridge) (int, net.Conn) {
	t.Helper()
	return connect(t, b, "CONNECT", gateTarget(l), "nod", b.proxy.secret())
}

// proxyClient is an HTTP client that uses the proxy, as OkHttp does.
func proxyClient(l *testlab.Lab, b *bridge) *http.Client {
	return &http.Client{
		Timeout: 15 * time.Second,
		Transport: &http.Transport{
			DisableKeepAlives: true,
			TLSClientConfig:   &tls.Config{RootCAs: l.CAPool()},
			Proxy: func(*http.Request) (*url.URL, error) {
				return &url.URL{Scheme: "http", User: url.UserPassword("nod", b.proxy.secret()),
					Host: fmt.Sprintf("127.0.0.1:%d", b.proxy.endpoint())}, nil
			},
		},
	}
}

func getThroughProxy(l *testlab.Lab, b *bridge) (string, error) {
	res, err := proxyClient(l, b).Get("https://" + l.GateHost() + "/")
	if err != nil {
		return "", err
	}
	defer res.Body.Close()
	body, err := io.ReadAll(res.Body)
	return string(body), err
}

func TestProxyTunnelsToTheGate(t *testing.T) {
	l, b, _ := startBridge(t)
	if body, err := getThroughProxy(l, b); err != nil || body != "nod-gate stub" {
		t.Fatalf("GET /: %q, %v", body, err)
	}
	if got, want := b.proxy.countersJSON(), `{"method":0,"target":0,"credential":0,"peerChanged":0}`; got != want {
		t.Errorf("counters %s, want %s", got, want)
	}
	if s := b.proxy.secret(); len(s) != 43 {
		t.Errorf("the credential has %d characters, want 43", len(s))
	}
}

func TestProxyRefusals(t *testing.T) {
	l, b, _ := startBridge(t)
	good, gate := b.proxy.secret(), gateTarget(l)
	tests := []struct {
		name, method, target, user, credential string
		want                                   int
		counters                               string
	}{
		{"no credential", "CONNECT", gate, "", "", 407, `{"method":0,"target":0,"credential":1,"peerChanged":0}`},
		{"wrong credential", "CONNECT", gate, "nod", strings.Repeat("A", 43), 407, `{"method":0,"target":0,"credential":2,"peerChanged":0}`},
		{"other user", "CONNECT", gate, "root", good, 407, `{"method":0,"target":0,"credential":3,"peerChanged":0}`},
		{"half the credential", "CONNECT", gate, "nod", good[:20], 407, `{"method":0,"target":0,"credential":4,"peerChanged":0}`},
		// Without the credential, nobody learns which methods and hosts are allowed.
		{"GET without a credential", "GET", "http://example.org/", "", "", 407, `{"method":0,"target":0,"credential":5,"peerChanged":0}`},
		{"GET", "GET", "http://" + l.GateHost() + "/", "nod", good, 405, `{"method":1,"target":0,"credential":5,"peerChanged":0}`},
		{"lower case method", "connect", gate, "nod", good, 405, `{"method":2,"target":0,"credential":5,"peerChanged":0}`},
		{"other host", "CONNECT", "example.org:443", "nod", good, 403, `{"method":2,"target":1,"credential":5,"peerChanged":0}`},
		{"other node", "CONNECT", "printer." + testlab.Domain + ":443", "nod", good, 403, `{"method":2,"target":2,"credential":5,"peerChanged":0}`},
		{"port 8443", "CONNECT", l.GateHost() + ":8443", "nod", good, 403, `{"method":2,"target":3,"credential":5,"peerChanged":0}`},
		{"port by name", "CONNECT", l.GateHost() + ":https", "nod", good, 403, `{"method":2,"target":4,"credential":5,"peerChanged":0}`},
		{"no port", "CONNECT", l.GateHost(), "nod", good, 403, `{"method":2,"target":5,"credential":5,"peerChanged":0}`},
		{"trailing dot", "CONNECT", l.GateHost() + ".:443", "nod", good, 403, `{"method":2,"target":6,"credential":5,"peerChanged":0}`},
		{"the gate in capitals", "CONNECT", strings.ToUpper(l.GateHost()) + ":443", "nod", good, 200, `{"method":2,"target":6,"credential":5,"peerChanged":0}`},
	}
	for _, tt := range tests {
		code, conn := connect(t, b, tt.method, tt.target, tt.user, tt.credential)
		if code != tt.want {
			t.Errorf("%s: %d, want %d", tt.name, code, tt.want)
		}
		if got := b.proxy.countersJSON(); got != tt.counters {
			t.Errorf("%s: counters %s, want %s", tt.name, got, tt.counters)
		}
		if code != 200 {
			if _, err := conn.Read(make([]byte, 1)); err != io.EOF {
				t.Errorf("%s: the connection is still open: %v", tt.name, err)
			}
		}
	}
}

// Two credentials in one request, of which one is right, are not an answer to which counts.
func TestProxyRefusesTwoCredentials(t *testing.T) {
	l, b, _ := startBridge(t)
	conn := dialProxy(t, b)
	good := base64.StdEncoding.EncodeToString([]byte("nod:" + b.proxy.secret()))
	fmt.Fprintf(conn, "CONNECT %s HTTP/1.1\r\nHost: x\r\nProxy-Authorization: Basic %s\r\nProxy-Authorization: Basic AAAA\r\n\r\n", gateTarget(l), good)
	if code := readAnswer(t, conn); code != 407 {
		t.Errorf("got %d, want 407", code)
	}
}

// The port and the credential stay the same whatever the node does (NET-9).
func TestProxyWhileNodeIsDown(t *testing.T) {
	l := startLab(t, testlab.Options{})
	b := newBridge(t)
	port, secret := b.proxy.endpoint(), b.proxy.secret()
	if port == 0 {
		t.Fatal("no port")
	}
	check := func(when string, want int) {
		t.Helper()
		if code, _ := tunnel(t, l, b); code != want {
			t.Errorf("%s: %d, want %d", when, code, want)
		}
		if b.proxy.endpoint() != port || b.proxy.secret() != secret {
			t.Errorf("%s: another port or credential", when)
		}
	}
	check("before a start", 503)
	c := labConfig(t, l)
	mustStart(t, &b.node, c)
	check("while it runs", 200)
	b.node.stop()
	check("after a stop", 503)
	c.authKey = ""
	mustStart(t, &b.node, c)
	check("after another start", 200)
	if got, want := b.proxy.countersJSON(), `{"method":0,"target":0,"credential":0,"peerChanged":0}`; got != want {
		t.Errorf("counters %s, want %s", got, want)
	}
}

func TestStopEndsTheTunnels(t *testing.T) {
	l, b, _ := startBridge(t)
	code, conn := tunnel(t, l, b)
	if code != 200 {
		t.Fatalf("CONNECT: %d", code)
	}
	begin := time.Now()
	go b.node.stop()
	if _, err := conn.Read(make([]byte, 1)); err == nil {
		t.Error("the tunnel still carries data")
	}
	if d := time.Since(begin); d > 2*time.Second {
		t.Errorf("the tunnel ended after %v", d)
	}
}

func TestProxyClosesAfterLogout(t *testing.T) {
	l, b, _ := startBridge(t)
	port, secret := b.proxy.endpoint(), b.proxy.secret()
	code, open := tunnel(t, l, b)
	if code != 200 {
		t.Fatalf("CONNECT: %d", code)
	}
	if err := b.logout(5000); err != nil {
		t.Fatalf("logout: %v", err)
	}
	if conn, err := net.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", port)); err == nil {
		conn.Close()
		t.Error("the old port still answers")
	}
	if _, err := open.Read(make([]byte, 1)); err == nil {
		t.Error("a tunnel outlived the sign-out")
	}
	if b.proxy.endpoint() == 0 || b.proxy.secret() == secret {
		t.Error("the next endpoint has no port or the old credential")
	}
	if code, _ := connect(t, b, "CONNECT", gateTarget(l), "nod", secret); code != 407 {
		t.Errorf("the old credential: %d, want 407", code)
	}
}

// A request can be half way through the proxy when the sign-out comes.
func TestProxyLogoutDuringARequest(t *testing.T) {
	b := newBridge(t)
	b.proxy.allowedHost = func() string { return "gate.tail-example.ts.net" }
	header := textproto.MIMEHeader{"Proxy-Authorization": {
		"Basic " + base64.StdEncoding.EncodeToString([]byte("nod:"+b.proxy.secret()))}}
	client, other := net.Pipe()
	defer other.Close()
	generation := b.proxy.startWaiting(client)
	if code := b.proxy.refusal("CONNECT", "gate.tail-example.ts.net:443", header); code != 0 {
		t.Fatalf("before the sign-out: %d", code)
	}
	b.proxy.close()
	if b.proxy.takePlace(generation, client) {
		t.Error("a request from before the sign-out got a tunnel")
	}
	if code := b.proxy.refusal("CONNECT", "gate.tail-example.ts.net:443", header); code != 407 {
		t.Errorf("the old credential after the sign-out: %d, want 407", code)
	}
	if _, err := client.Read(make([]byte, 1)); err != io.ErrClosedPipe {
		t.Errorf("the waiting connection: %v, want it closed", err)
	}
}

// A dial can succeed after the sign-out.
func TestProxyLogoutDuringADial(t *testing.T) {
	gate, server := net.Pipe()
	b := newBridge(t)
	b.proxy.allowedHost = func() string { return "gate.tail-example.ts.net" }
	dialling, signedOut := make(chan bool), make(chan bool)
	b.proxy.dial = func(context.Context) (net.Conn, error) {
		close(dialling)
		<-signedOut
		return gate, nil
	}
	go func() {
		<-dialling
		b.proxy.close()
		close(signedOut)
	}()
	if code, _ := connect(t, b, "CONNECT", "gate.tail-example.ts.net:443", "nod", b.proxy.secret()); code != 0 {
		t.Errorf("an answer after the sign-out: %d", code)
	}
	server.SetReadDeadline(time.Now().Add(5 * time.Second))
	if _, err := server.Read(make([]byte, 1)); err != io.EOF {
		t.Errorf("the gate's end: %v, want it closed", err)
	}
}

func TestDialRefusesAnotherPeerBehindTheName(t *testing.T) {
	l, b, _ := startBridge(t)
	first := l.GateStableID()
	if err := b.node.pinGate(first); err != nil {
		t.Fatalf("pinGate: %v", err)
	}
	if code, _ := tunnel(t, l, b); code != 200 {
		t.Fatalf("the pinned gate: %d", code)
	}
	if err := l.RestartGate(false); err != nil {
		t.Fatal(err)
	}
	eventually(t, "the new gate in the peer list", 10*time.Second, func() bool {
		peers := readStatus(t, &b.node).Peers
		return len(peers) == 1 && peers[0].StableID == l.GateStableID() && peers[0].StableID != first
	})
	if code, _ := tunnel(t, l, b); code != 403 {
		t.Errorf("another node with the gate's name: %d, want 403", code)
	}
	if got, want := b.proxy.countersJSON(), `{"method":0,"target":0,"credential":0,"peerChanged":1}`; got != want {
		t.Errorf("counters %s, want %s", got, want)
	}
}

// What the first look at the peers found can be out of date when the dial is through.
func TestDialLooksAgainOnceConnected(t *testing.T) {
	for name, tt := range map[string]struct {
		meanwhile func(*testing.T, *testlab.Lab, *bridge)
		want      error
	}{
		"another node": {func(t *testing.T, l *testlab.Lab, b *bridge) {
			if err := b.node.pinGate("nANOTHER"); err != nil {
				t.Fatal(err)
			}
		}, errPeerChanged},
		// The app raises an alarm for errPeerChanged, so it has to be another node.
		"the same node elsewhere": {func(t *testing.T, l *testlab.Lab, b *bridge) {
			l.SetGateMoving(true)
			eventually(t, "the gate's new address", 5*time.Second, func() bool {
				peers := readStatus(t, &b.node).Peers
				return len(peers) == 1 && len(peers[0].TailscaleIPs) > 1 && peers[0].TailscaleIPs[0] == "100.100.101.1"
			})
		}, errNoGate},
	} {
		t.Run(name, func(t *testing.T) {
			l, b, _ := startBridge(t)
			l.SetGateShut(true)
			b.node.dialLimit = 300 * time.Millisecond
			eventually(t, "no way to the gate", 10*time.Second, func() bool {
				conn, err := b.node.dialGate(context.Background())
				if err == nil {
					conn.Close()
				}
				return err != nil
			})
			b.node.dialLimit = 10 * time.Second
			result := make(chan error, 1)
			go func() {
				conn, err := b.node.dialGate(context.Background())
				if err == nil {
					conn.Close()
				}
				result <- err
			}()
			time.Sleep(300 * time.Millisecond) // the first look is done, and the dial waits
			tt.meanwhile(t, l, b)
			l.SetGateShut(false)
			if err := <-result; err != tt.want {
				t.Errorf("dialGate = %v, want %v", err, tt.want)
			}
		})
	}
}

// The pin of an earlier enrollment comes with the config.
func TestStartWithAPin(t *testing.T) {
	l, b := startLab(t, testlab.Options{}), newBridge(t)
	c := labConfig(t, l)
	c.GateStableID = "nANOTHER"
	mustStart(t, &b.node, c)
	if code, _ := tunnel(t, l, b); code != 403 {
		t.Errorf("not the pinned node: %d, want 403", code)
	}
	b.node.stop()
	c.GateStableID = l.GateStableID()
	mustStart(t, &b.node, c)
	if code, _ := tunnel(t, l, b); code != 200 {
		t.Errorf("the pinned node: %d, want 200", code)
	}
}

func TestPinGateNeverChangesAPin(t *testing.T) {
	_, b, _ := startBridge(t)
	for _, tt := range []struct {
		id   string
		want error
	}{{"", errInternal}, {"nONE", nil}, {"nONE", nil}, {"nTWO", errInternal}, {"", errInternal}} {
		if err := b.node.pinGate(tt.id); err != tt.want {
			t.Errorf("pinGate(%q) = %v, want %v", tt.id, err, tt.want)
		}
	}
	b.node.stop()
	if err := b.node.pinGate("nONE"); err != errInternal {
		t.Errorf("pinGate without a node = %v", err)
	}
}

func TestDialFollowsAddressOfPinnedPeer(t *testing.T) {
	l, b, _ := startBridge(t)
	if err := b.node.pinGate(l.GateStableID()); err != nil {
		t.Fatal(err)
	}
	if _, err := getThroughProxy(l, b); err != nil {
		t.Fatal(err)
	}
	addr, err := l.MoveGate()
	if err != nil {
		t.Fatal(err)
	}
	eventually(t, "the new address in the peer list", 10*time.Second, func() bool {
		peers := readStatus(t, &b.node).Peers
		return len(peers) == 1 && len(peers[0].TailscaleIPs) == 1 && peers[0].TailscaleIPs[0] == addr.String()
	})
	// The gate's own node may hear of its address a moment later.
	b.node.dialLimit = time.Second
	eventually(t, "the gate under its new address", 10*time.Second, func() bool {
		body, err := getThroughProxy(l, b)
		return err == nil && body == "nod-gate stub"
	})
}

func TestProxySixteenTunnels(t *testing.T) {
	l, b, _ := startBridge(t)
	var open []net.Conn
	for i := range 16 {
		code, conn := tunnel(t, l, b)
		if code != 200 {
			t.Fatalf("tunnel %d: %d", i+1, code)
		}
		open = append(open, conn)
	}
	if code, _ := tunnel(t, l, b); code != 503 {
		t.Errorf("tunnel 17: %d, want 503", code)
	}
	open[3].Close()
	eventually(t, "a free place", 5*time.Second, func() bool { code, _ := tunnel(t, l, b); return code == 200 })
}

func TestProxyIdleTunnelCloses(t *testing.T) {
	l, b := startLab(t, testlab.Options{}), newBridge(t)
	b.proxy.idleLimit = 400 * time.Millisecond
	mustStart(t, &b.node, labConfig(t, l))

	// The stub's stream sends a line every 250 ms, so it is never idle.
	res, err := proxyClient(l, b).Get("https://" + l.GateHost() + "/stream")
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	lines, begin := bufio.NewScanner(res.Body), time.Now()
	for time.Since(begin) < 2*time.Second {
		if !lines.Scan() {
			t.Fatalf("the stream ended after %v: %v", time.Since(begin), lines.Err())
		}
	}

	code, conn := tunnel(t, l, b)
	if code != 200 {
		t.Fatal(code)
	}
	begin = time.Now()
	conn.Read(make([]byte, 1))
	if d := time.Since(begin); d < 300*time.Millisecond || d > 2*time.Second {
		t.Errorf("an idle tunnel closed after %v, want 400 ms", d)
	}
}

// The client says that it is done and still reads, as HTTP/1.0 clients do.
func TestProxyHalfClose(t *testing.T) {
	gate, server := net.Pipe()
	b := newBridge(t)
	b.proxy.allowedHost = func() string { return "gate.tail-example.ts.net" }
	b.proxy.dial = func(context.Context) (net.Conn, error) { return halfCloser{gate}, nil }
	code, conn := connect(t, b, "CONNECT", "gate.tail-example.ts.net:443", "nod", b.proxy.secret())
	if code != 200 {
		t.Fatal(code)
	}
	go func() {
		buf := make([]byte, 8)
		n, _ := io.ReadFull(server, buf[:4])
		server.Read(buf[4:5]) // the half close
		server.Write(append([]byte("got "), buf[:n]...))
		server.Close()
	}()
	io.WriteString(conn, "ping")
	conn.(*net.TCPConn).CloseWrite()
	if got, err := io.ReadAll(conn); err != nil || string(got) != "got ping" {
		t.Errorf("read %q, %v", got, err)
	}
}

// The app is done and the gate never ends its side.
func TestProxyHalfClosedTunnelCloses(t *testing.T) {
	gate, server := net.Pipe()
	go io.Copy(io.Discard, server)
	b := newBridge(t)
	b.proxy.lingerLimit = 300 * time.Millisecond
	b.proxy.allowedHost = func() string { return "gate.tail-example.ts.net" }
	b.proxy.dial = func(context.Context) (net.Conn, error) { return halfCloser{gate}, nil }
	code, conn := connect(t, b, "CONNECT", "gate.tail-example.ts.net:443", "nod", b.proxy.secret())
	if code != 200 {
		t.Fatal(code)
	}
	begin := time.Now()
	conn.(*net.TCPConn).CloseWrite()
	conn.Read(make([]byte, 1))
	if d := time.Since(begin); d < 200*time.Millisecond || d > 2*time.Second {
		t.Errorf("closed after %v, want 300 ms", d)
	}
}

// halfCloser gives a pipe a CloseWrite, which the other side sees as one zero byte.
type halfCloser struct{ net.Conn }

func (h halfCloser) CloseWrite() error { _, err := h.Write([]byte{0}); return err }

// Any app can read this answer. It must not tell which app has the port.
func TestProxyRefusalNamesNoApp(t *testing.T) {
	_, b, _ := startBridge(t)
	conn := dialProxy(t, b)
	io.WriteString(conn, "GET / HTTP/1.1\r\nHost: x\r\n\r\n")
	got, _ := io.ReadAll(conn)
	want := "HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"proxy\"\r\n" +
		"Content-Length: 0\r\nConnection: close\r\n\r\n"
	if string(got) != want {
		t.Errorf("%q, want %q", got, want)
	}
}

func TestProxyFloodOfIdleConnections(t *testing.T) {
	l, b, _ := startBridge(t)
	b.proxy.requestLimit = 30 * time.Second // so that only the limit of 64 closes them
	var silent []net.Conn
	for range 500 {
		silent = append(silent, dialProxy(t, b))
	}
	begin := time.Now()
	if code, _ := tunnel(t, l, b); code != 200 {
		t.Fatalf("CONNECT during the flood: %d", code)
	}
	if d := time.Since(begin); d > 2*time.Second {
		t.Errorf("that took %v", d)
	}
	open := 0
	for _, conn := range silent {
		conn.SetReadDeadline(time.Now().Add(20 * time.Millisecond))
		var timeout net.Error
		if _, err := conn.Read(make([]byte, 1)); errors.As(err, &timeout) && timeout.Timeout() {
			open++
		}
	}
	// The tunnel's own request took a place for a moment, so one less may be left.
	if open != maxWaiting && open != maxWaiting-1 {
		t.Errorf("%d silent connections are open, want %d", open, maxWaiting)
	}
}

func TestProxySlowRequestCloses(t *testing.T) {
	_, b, _ := startBridge(t)
	conn := dialProxy(t, b)
	begin := time.Now()
	go func() {
		for _, c := range "CONNECT gate.tail-example.ts.net:443 HTTP/1.1\r\n" {
			if _, err := conn.Write([]byte{byte(c)}); err != nil {
				return
			}
			time.Sleep(100 * time.Millisecond)
		}
	}()
	if code := readAnswer(t, conn); code != 0 {
		t.Errorf("an answer: %d", code)
	}
	if d := time.Since(begin); d < 400*time.Millisecond || d > 1500*time.Millisecond {
		t.Errorf("closed after %v, want 500 ms", d)
	}
}

func TestProxyHeaderLimit(t *testing.T) {
	l, b, _ := startBridge(t)
	auth := base64.StdEncoding.EncodeToString([]byte("nod:" + b.proxy.secret()))
	for size, want := range map[int]int{7 << 10: 200, 9 << 10: 0} {
		conn := dialProxy(t, b)
		fmt.Fprintf(conn, "CONNECT %s HTTP/1.1\r\nHost: x\r\nProxy-Authorization: Basic %s\r\nX-Fill: %s\r\n\r\n", gateTarget(l), auth, strings.Repeat("a", size))
		if code := readAnswer(t, conn); code != want {
			t.Errorf("%d bytes of header: %d, want %d", size, code, want)
		}
	}
}

// Bytes that come right behind the request belong to the tunnel.
func TestProxyKeepsEarlyBytes(t *testing.T) {
	gate, server := net.Pipe()
	defer server.Close()
	b := newBridge(t)
	b.proxy.allowedHost = func() string { return "gate.tail-example.ts.net" }
	b.proxy.dial = func(context.Context) (net.Conn, error) { return gate, nil }
	conn := dialProxy(t, b)
	auth := base64.StdEncoding.EncodeToString([]byte("nod:" + b.proxy.secret()))
	fmt.Fprintf(conn, "CONNECT gate.tail-example.ts.net:443 HTTP/1.1\r\nHost: x\r\nProxy-Authorization: Basic %s\r\n\r\nearly", auth)
	got := make([]byte, 5)
	server.SetReadDeadline(time.Now().Add(5 * time.Second))
	if _, err := io.ReadFull(server, got); err != nil || string(got) != "early" {
		t.Errorf("the gate got %q, %v", got, err)
	}
}

func TestProxyListensOnLoopbackOnly(t *testing.T) {
	b := newBridge(t)
	b.proxy.endpoint()
	if addr := b.proxy.listener.Addr().(*net.TCPAddr); !addr.IP.Equal(net.IPv4(127, 0, 0, 1)) {
		t.Errorf("the proxy listens on %v", addr)
	}
}

// No input makes the proxy panic, and none opens a tunnel without the credential.
func FuzzProxyRequest(f *testing.F) {
	const host = "gate.tail-example.ts.net"
	p := &proxy{requestLimit: 100 * time.Millisecond, idleLimit: 10 * time.Millisecond}
	p.credential = strings.Repeat("k", 43)
	auth := "Proxy-Authorization: Basic " + base64.StdEncoding.EncodeToString([]byte("nod:"+p.credential)) + "\r\n"
	dialled := false
	p.allowedHost = func() string { return host }
	p.dial = func(context.Context) (net.Conn, error) { dialled = true; return nil, errNoGate }
	for _, request := range []string{
		"CONNECT " + host + ":443 HTTP/1.1\r\nHost: x\r\n" + auth + "\r\n",
		"CONNECT " + host + ":443 HTTP/1.1\r\nHost: x\r\n\r\n",
		"CONNECT " + host + ":443 HTTP/1.1\r\nHost: x\r\n" + auth + auth + "\r\n",
		"GET / HTTP/1.1\r\nHost: x\r\n" + auth + "\r\n",
		"CONNECT [::1]:443 HTTP/1.0\r\n" + auth + "\r\n",
		"CONNECT " + host + ":443 HTTP/1.1\r\n proxy-authorization: Basic\r\n\tx\r\n\r\n",
		"\x16\x03\x01\x02\x00\x01\x00", "\r\n\r\n", "",
	} {
		f.Add([]byte(request))
	}
	f.Fuzz(func(t *testing.T, request []byte) {
		dialled = false
		client, server := net.Pipe()
		done := make(chan struct{})
		go func() { p.serve(server); close(done) }()
		go io.Copy(io.Discard, client)
		client.SetWriteDeadline(time.Now().Add(200 * time.Millisecond))
		client.Write(request)
		client.Close()
		<-done
		if dialled && !strings.Contains(string(request), strings.TrimSuffix(strings.TrimPrefix(auth, "Proxy-Authorization: "), "\r\n")) {
			t.Fatalf("a tunnel for %q", request)
		}
	})
}
