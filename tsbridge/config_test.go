package tsbridge

import (
	"errors"
	"reflect"
	"slices"
	"strings"
	"testing"
)

func goodSettings() *settings {
	return &settings{
		Config: Config{
			StateDir:    "/data/user/0/app/no_backup/tailscale",
			Hostname:    "phone-1a2b",
			AllowedHost: "gate.tail-example.ts.net",
			TimeoutMs:   30000,
		},
		stateKey: make([]byte, 32),
	}
}

func TestCheck(t *testing.T) {
	tests := []struct {
		name   string
		change func(*settings)
		ok     bool
	}{
		{"good", func(c *settings) {}, true},
		{"shortest timeout", func(c *settings) { c.TimeoutMs = 1000 }, true},
		{"longest timeout", func(c *settings) { c.TimeoutMs = 120000 }, true},
		{"63 character host name", func(c *settings) { c.Hostname = strings.Repeat("a", 63) }, true},
		{"auth key and pin", func(c *settings) { c.authKey = "tskey-auth-example"; c.GateStableID = "nExample" }, true},

		{"no state folder", func(c *settings) { c.StateDir = "" }, false},
		{"relative state folder", func(c *settings) { c.StateDir = "no_backup/tailscale" }, false},
		{"unclean state folder", func(c *settings) { c.StateDir = "/data/../etc" }, false},
		{"31 byte key", func(c *settings) { c.stateKey = make([]byte, 31) }, false},
		{"33 byte key", func(c *settings) { c.stateKey = make([]byte, 33) }, false},
		{"no key", func(c *settings) { c.stateKey = nil }, false},
		{"no host name", func(c *settings) { c.Hostname = "" }, false},
		{"64 character host name", func(c *settings) { c.Hostname = strings.Repeat("a", 64) }, false},
		{"upper case host name", func(c *settings) { c.Hostname = "Phone-1" }, false},
		{"host name with a dot", func(c *settings) { c.Hostname = "phone.1" }, false},
		{"no gate", func(c *settings) { c.AllowedHost = "" }, false},
		{"upper case gate", func(c *settings) { c.AllowedHost = "Gate.tail-example.ts.net" }, false},
		{"gate with a port", func(c *settings) { c.AllowedHost = "gate.tail-example.ts.net:443" }, false},
		{"gate with a trailing dot", func(c *settings) { c.AllowedHost = "gate.tail-example.ts.net." }, false},
		{"gate with an empty label", func(c *settings) { c.AllowedHost = "gate..ts.net" }, false},
		{"gate outside ts.net", func(c *settings) { c.AllowedHost = "gate.example.org" }, false},
		{"gate that only ends like ts.net", func(c *settings) { c.AllowedHost = "gate.tail-example.evilts.net" }, false},
		{"ts.net alone", func(c *settings) { c.AllowedHost = "ts.net" }, false},
		{"gate without a tailnet", func(c *settings) { c.AllowedHost = "example.ts.net" }, false},
		{"IPv4 gate", func(c *settings) { c.AllowedHost = "100.64.0.1" }, false},
		{"IPv6 gate", func(c *settings) { c.AllowedHost = "fd7a:115c:a1e0::1" }, false},
		{"short timeout", func(c *settings) { c.TimeoutMs = 999 }, false},
		{"long timeout", func(c *settings) { c.TimeoutMs = 120001 }, false},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			c := goodSettings()
			tt.change(c)
			err := c.check()
			if tt.ok && err != nil {
				t.Errorf("check() = %v, want nil", err)
			}
			if !tt.ok && !errors.Is(err, errInternal) {
				t.Errorf("check() = %v, want %v", err, errInternal)
			}
		})
	}
	if err := Start(nil, make([]byte, 32), ""); !errors.Is(err, errInternal) {
		t.Errorf("Start without a Config = %v, want %v", err, errInternal)
	}
}

// Kotlin gets a getter for every field of Config, and all of them in its toString().
func TestConfigHoldsNoSecret(t *testing.T) {
	var got []string
	for _, f := range reflect.VisibleFields(reflect.TypeFor[Config]()) {
		got = append(got, f.Name)
	}
	if want := []string{"StateDir", "Hostname", "AllowedHost", "GateStableID", "TimeoutMs", "TagForNod"}; !slices.Equal(got, want) {
		t.Errorf("fields %v, want %v", got, want)
	}
	// Kotlin could call a method, and one that takes the key is the easy way around this test.
	if n := reflect.TypeFor[*Config]().NumMethod(); n != 0 {
		t.Errorf("%d exported methods, want none", n)
	}
}

// Kotlin tells the errors apart by their text alone, so no detail may be added to it.
func TestErrorTexts(t *testing.T) {
	for err, want := range map[error]string{
		errNeedsLogin:      "needs-login",
		errStateUnreadable: "state-unreadable",
		errNoNetwork:       "no-network",
		errTimeout:         "timeout",
		errInternal:        "internal",
		errTagsRefused:     "tags-refused",
	} {
		if err.Error() != want {
			t.Errorf("error text %q, want %q", err, want)
		}
	}
}
