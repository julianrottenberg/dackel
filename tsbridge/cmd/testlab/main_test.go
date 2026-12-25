package main

import (
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"nodandroid/tsbridge/internal/testlab"
)

func TestAdmin(t *testing.T) {
	lab, err := testlab.Start(testlab.Options{})
	if err != nil {
		t.Fatal(err)
	}
	defer lab.Close()
	server := httptest.NewServer(admin(lab))
	defer server.Close()
	before := lab.GateStableID()
	for _, tt := range []struct {
		method, path string
		want         int
	}{
		{"POST", "complete-login?url=http://example.org/auth/x", 400},
		{"POST", "add-peer?name=printer", 200},
		{"POST", "add-peer", 400},
		{"POST", "remove-peers", 200},
		{"POST", "inbound-rule?on=true", 200},
		{"POST", "inbound-rule", 400},
		{"POST", "maps-off?on=false", 200},
		{"POST", "sign-ins-off?on=0", 200},
		{"POST", "gate-shut?on=false", 200},
		{"POST", "gate-moving?on=false", 200},
		{"POST", "busy?registrations=0", 200},
		{"POST", "busy", 400},
		{"POST", "app-key-expiry?in=1h", 400}, // there is no app
		{"POST", "sign-app", 400},
		{"POST", "move-gate", 200},
		{"POST", "lock-on", 200},
		{"POST", "restart-gate?same=true", 200},
		{"GET", "restart-gate?same=true", 405},
		{"GET", "registrations", 200},
		{"GET", "hostinfo", 200},
	} {
		req, _ := http.NewRequest(tt.method, server.URL+"/lab/"+tt.path, nil)
		res, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		body, _ := io.ReadAll(res.Body)
		res.Body.Close()
		if res.StatusCode != tt.want {
			t.Errorf("%s %s: %d %s, want %d", tt.method, tt.path, res.StatusCode, strings.TrimSpace(string(body)), tt.want)
		}
	}
	if lab.GateStableID() != before {
		t.Error("restart-gate?same=true changed the gate's identity")
	}
}
