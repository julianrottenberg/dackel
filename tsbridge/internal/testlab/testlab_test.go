package testlab

import (
	"context"
	"crypto/tls"
	"io"
	"net"
	"net/http"
	"testing"
	"time"

	"tailscale.com/tsnet"
)

// join adds a plain tsnet node, so the lab is tested without tsbridge.
func join(t *testing.T, l *Lab) (*tsnet.Server, context.Context) {
	t.Helper()
	ctx, cancel := context.WithTimeout(t.Context(), 30*time.Second)
	t.Cleanup(cancel)
	s := &tsnet.Server{
		Dir:           t.TempDir(),
		Hostname:      "app",
		ControlURL:    l.ControlURL(),
		AuthKey:       AuthKey,
		AdvertiseTags: []string{AppTag},
		UserLogf:      t.Logf,
	}
	t.Cleanup(func() { s.Close() })
	if _, err := s.Up(ctx); err != nil {
		t.Fatalf("Up: %v", err)
	}
	return s, ctx
}

func start(t *testing.T, o Options) *Lab {
	t.Helper()
	l, err := Start(o)
	if err != nil {
		t.Fatalf("Start: %v", err)
	}
	t.Cleanup(l.Close)
	return l
}

func get(ctx context.Context, l *Lab, s *tsnet.Server) (string, error) {
	client := &http.Client{Transport: &http.Transport{
		DisableKeepAlives: true,
		TLSClientConfig:   &tls.Config{RootCAs: l.CAPool()},
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			return s.Dial(ctx, network, addr)
		},
	}}
	req, err := http.NewRequestWithContext(ctx, "GET", "https://"+l.GateHost()+"/", nil)
	if err != nil {
		return "", err
	}
	res, err := client.Do(req)
	if err != nil {
		return "", err
	}
	defer res.Body.Close()
	body, err := io.ReadAll(res.Body)
	return string(body), err
}

func wantStub(t *testing.T, ctx context.Context, l *Lab, s *tsnet.Server) {
	t.Helper()
	if body, err := get(ctx, l, s); err != nil || body != "nod-gate stub" {
		t.Fatalf("GET /: %q, %v", body, err)
	}
}

// answers gives each try two seconds: one that began before the gate moved goes to the
// old address and would wait for its answer for minutes.
func answers(ctx context.Context, l *Lab, s *tsnet.Server) bool {
	ctx, cancel := context.WithTimeout(ctx, 2*time.Second)
	defer cancel()
	_, err := get(ctx, l, s)
	return err == nil
}

func TestLabServesTheGate(t *testing.T) {
	l := start(t, Options{})
	s, ctx := join(t, l)
	wantStub(t, ctx, l, s)

	lc, _ := s.LocalClient()
	status, err := lc.Status(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(status.Peer) != 1 {
		t.Errorf("the app sees %d devices, want the gate alone", len(status.Peer))
	}
	for _, p := range status.Peer {
		if string(p.ID) != l.GateStableID() || p.DNSName != l.GateHost()+"." {
			t.Errorf("the app sees %s %s", p.ID, p.DNSName)
		}
	}
	if tags := status.Self.Tags; tags == nil || tags.Len() != 1 || tags.At(0) != AppTag {
		t.Errorf("the app's tags: %v", tags)
	}
}

func TestLabMovesAndReplacesTheGate(t *testing.T) {
	l := start(t, Options{})
	s, ctx := join(t, l)
	wantStub(t, ctx, l, s)
	id := l.GateStableID()

	if _, err := l.MoveGate(); err != nil {
		t.Fatal(err)
	}
	eventually(t, func() bool { return answers(ctx, l, s) })
	if l.GateStableID() != id {
		t.Error("a move changed the gate's stable ID")
	}
	if err := l.RestartGate(false); err != nil {
		t.Fatal(err)
	}
	if l.GateStableID() == id {
		t.Error("a new gate has the old stable ID")
	}
	eventually(t, func() bool { return answers(ctx, l, s) })
}

func eventually(t *testing.T, ok func() bool) {
	t.Helper()
	for end := time.Now().Add(20 * time.Second); time.Now().Before(end); time.Sleep(50 * time.Millisecond) {
		if ok() {
			return
		}
	}
	t.Fatal("not within 20 s")
}
