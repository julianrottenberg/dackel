package tsbridge

import (
	"bufio"
	"context"
	"crypto/rand"
	"crypto/subtle"
	"encoding/base64"
	"io"
	"net"
	"net/textproto"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// The limits of NET-9.
const (
	maxTunnels   = 16
	maxWaiting   = 64
	maxHeader    = 8 << 10
	requestLimit = 500 * time.Millisecond
	idleLimit    = 5 * time.Minute
	// lingerLimit is the idle limit once one side is done.
	lingerLimit = 10 * time.Second

	proxyUser = "nod"
)

// proxy is the loopback CONNECT proxy, the app's only way to the gate (NET-9). Any app on
// the phone can reach its port, so it tells nobody without the credential anything.
type proxy struct {
	dial        func(context.Context) (net.Conn, error)
	allowedHost func() string // empty while the node is down

	requestLimit, idleLimit, lingerLimit time.Duration

	mu         sync.Mutex
	listener   net.Listener // nil before the first endpoint call and after a sign-out
	credential string
	generation int               // counts the sign-outs
	waiting    []net.Conn        // without a complete, authenticated request yet, oldest first
	tunnels    map[net.Conn]bool // the app's ends, from before the dial on
	counters   proxyCounters
}

// proxyCounters counts the refusals for About and the security log (DAT-8).
type proxyCounters struct {
	Method      int `json:"method"`
	Target      int `json:"target"`
	Credential  int `json:"credential"`
	PeerChanged int `json:"peerChanged"`
}

// open starts the listener if there is none.
func (p *proxy) open() {
	if p.listener != nil {
		return
	}
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return
	}
	secret := make([]byte, 32)
	rand.Read(secret) // never fails
	p.listener = ln
	p.credential = base64.RawURLEncoding.EncodeToString(secret)
	go p.accept(ln)
}

// endpoint is the proxy's port, or 0 when the phone has none to give.
func (p *proxy) endpoint() int {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.open()
	if p.listener == nil {
		return 0
	}
	return p.listener.Addr().(*net.TCPAddr).Port
}

func (p *proxy) secret() string {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.open()
	return p.credential
}

func (p *proxy) countersJSON() string {
	p.mu.Lock()
	defer p.mu.Unlock()
	return toJSON(p.counters)
}

// close ends the listener, the credential and every connection, at a sign-out.
func (p *proxy) close() {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.listener != nil {
		p.listener.Close()
		p.listener = nil
	}
	p.credential = ""
	p.generation++
	for _, conn := range p.waiting {
		conn.Close()
	}
	p.waiting = nil
	// The gate's end of a tunnel follows, also when its dial is still under way.
	for conn := range p.tunnels {
		conn.Close()
	}
}

func (p *proxy) accept(ln net.Listener) {
	for {
		conn, err := ln.Accept()
		if err == nil {
			go p.serve(conn)
			continue
		}
		p.mu.Lock()
		current := p.listener == ln
		p.mu.Unlock()
		if !current {
			return
		}
		time.Sleep(50 * time.Millisecond) // out of file descriptors, for example
	}
}

func (p *proxy) serve(conn net.Conn) {
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(p.requestLimit))
	generation := p.startWaiting(conn)
	in := bufio.NewReader(io.LimitReader(conn, maxHeader))
	method, target, header, err := readRequest(in)
	code := 0
	if err == nil {
		code = p.refusal(method, target, header)
	}
	p.stopWaiting(conn)
	if err != nil {
		return
	}
	if code != 0 {
		answer(conn, code)
		return
	}

	if !p.takePlace(generation, conn) {
		answer(conn, 503)
		return
	}
	defer p.freePlace(conn)
	gate, err := p.dial(context.Background()) // has its own time limit
	conn.SetDeadline(time.Now().Add(p.requestLimit))
	if err != nil {
		answer(conn, p.dialFailure(err))
		return
	}
	defer gate.Close()
	if answer(conn, 200) != nil {
		return
	}
	conn.SetDeadline(time.Time{})
	early, _ := in.Peek(in.Buffered())
	p.tunnel(conn, gate, early)
}

// startWaiting counts the connection among those without a request and closes the oldest
// of them when there are too many, so silent connections cannot keep the app out.
func (p *proxy) startWaiting(conn net.Conn) (generation int) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.waiting = append(p.waiting, conn)
	if len(p.waiting) > maxWaiting {
		p.waiting[0].Close()
		p.waiting = p.waiting[1:]
	}
	return p.generation
}

func (p *proxy) stopWaiting(conn net.Conn) {
	p.mu.Lock()
	defer p.mu.Unlock()
	for i, c := range p.waiting {
		if c == conn {
			p.waiting = append(p.waiting[:i:i], p.waiting[i+1:]...)
			return
		}
	}
}

func readRequest(in *bufio.Reader) (method, target string, header textproto.MIMEHeader, err error) {
	r := textproto.NewReader(in)
	line, err := r.ReadLine()
	if err != nil {
		return "", "", nil, err
	}
	parts := strings.Split(line, " ")
	if len(parts) != 3 || !strings.HasPrefix(parts[2], "HTTP/1.") {
		return "", "", nil, textproto.ProtocolError("not a request")
	}
	header, err = r.ReadMIMEHeader()
	return parts[0], parts[1], header, err
}

// refusal checks a request and returns the status code to refuse it with, or 0. The
// credential comes first: a caller without it learns nothing else.
func (p *proxy) refusal(method, target string, header textproto.MIMEHeader) int {
	host := p.allowedHost()
	p.mu.Lock()
	defer p.mu.Unlock()
	given := header["Proxy-Authorization"]
	want := "Basic " + base64.StdEncoding.EncodeToString([]byte(proxyUser+":"+p.credential))
	if p.credential == "" || len(given) != 1 || subtle.ConstantTimeCompare([]byte(given[0]), []byte(want)) != 1 {
		p.counters.Credential++
		return 407
	}
	if method != "CONNECT" {
		p.counters.Method++
		return 405
	}
	if host == "" {
		return 503
	}
	if name, ok := strings.CutSuffix(target, ":443"); !ok || !strings.EqualFold(name, host) {
		p.counters.Target++
		return 403
	}
	return 0
}

// takePlace reports false when all maxTunnels are taken, or a sign-out came after the request.
func (p *proxy) takePlace(generation int, client net.Conn) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.generation != generation || len(p.tunnels) >= maxTunnels {
		return false
	}
	if p.tunnels == nil {
		p.tunnels = map[net.Conn]bool{}
	}
	p.tunnels[client] = true
	return true
}

func (p *proxy) freePlace(client net.Conn) {
	p.mu.Lock()
	defer p.mu.Unlock()
	delete(p.tunnels, client)
}

func (p *proxy) dialFailure(err error) int {
	switch err {
	case errPeerChanged:
		p.mu.Lock()
		defer p.mu.Unlock()
		p.counters.PeerChanged++
		return 403
	case errNodeDown:
		return 503
	default:
		return 502
	}
}

func answer(conn net.Conn, code int) error {
	_, err := io.WriteString(conn, map[int]string{
		200: "HTTP/1.1 200 Connection established\r\n\r\n",
		403: "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
		405: "HTTP/1.1 405 Method Not Allowed\r\nAllow: CONNECT\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
		407: "HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"proxy\"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
		502: "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
		503: "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
	}[code])
	return err
}

// tunnel copies both ways until both sides are done, one fails, or nothing has moved for
// the idle limit.
func (p *proxy) tunnel(client, gate net.Conn, early []byte) {
	closeBoth := func() { client.Close(); gate.Close() }
	defer closeBoth()
	var limit atomic.Int64
	limit.Store(int64(p.idleLimit))
	idle := time.AfterFunc(p.idleLimit, closeBoth)
	defer idle.Stop()

	var both sync.WaitGroup
	copyAll := func(to, from net.Conn, first []byte) {
		if _, err := to.Write(first); err != nil {
			closeBoth()
			return
		}
		buf := make([]byte, 32<<10)
		for {
			n, err := from.Read(buf)
			idle.Reset(time.Duration(limit.Load()))
			if n > 0 {
				if _, err := to.Write(buf[:n]); err != nil {
					closeBoth()
					return
				}
			}
			if err == io.EOF {
				half, ok := to.(interface{ CloseWrite() error })
				if !ok || half.CloseWrite() != nil {
					closeBoth()
					return
				}
				limit.Store(int64(p.lingerLimit))
				idle.Reset(time.Duration(limit.Load()))
				return
			}
			if err != nil {
				closeBoth()
				return
			}
		}
	}
	both.Go(func() { copyAll(gate, client, early) })
	both.Go(func() { copyAll(client, gate, nil) })
	both.Wait()
}
