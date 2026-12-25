package tsbridge

import (
	"io"
	"log"
	"os"
	"strings"
	"testing"

	"tailscale.com/envknob"
)

// quiet runs once in the app. Here it runs again, with every variable set that Tailscale
// takes a server, a key or a log file from.
func TestQuietClearsTheEnvironment(t *testing.T) {
	names := []string{
		"TS_CONTROL_URL", "TS_AUTHKEY", "TS_AUTH_KEY", "TS_CLIENT_SECRET", "TS_CLIENT_ID", "TS_ID_TOKEN", "TS_AUDIENCE",
		"TS_LOG_TARGET", "TS_DEBUG_ALWAYS_USE_DERP", "TSNET_FORCE_LOGIN", "TAILSCALE_USE_WIP_CODE", "SSLKEYLOGFILE",
	}
	for _, name := range names {
		t.Setenv(name, "1") // and restores it afterwards
	}
	// Most of Tailscale's switches are read once, when the process starts.
	knob := envknob.RegisterBool("TS_DEBUG_NOD_EXAMPLE")
	envknob.Setenv("TS_DEBUG_NOD_EXAMPLE", "true")
	if !knob() {
		t.Fatal("the example knob does not work")
	}
	t.Setenv("SSL_CERT_DIR", "/data/misc/keychain/certs-added")
	t.Setenv("SSL_CERT_FILE", "/sdcard/ca.pem")
	quiet()
	for _, name := range names {
		if v, ok := os.LookupEnv(name); ok {
			t.Errorf("%s is still %q", name, v)
		}
		if envknob.String(name) != "" {
			t.Errorf("the knob %s is still set", name)
		}
	}
	for name, want := range map[string]string{
		"TS_NO_LOGS_NO_SUPPORT": "true",
		"TS_DISABLE_PORTMAPPER": "true",
		"SSL_CERT_DIR":          "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts",
		"SSL_CERT_FILE":         "/nonexistent",
	} {
		if got := os.Getenv(name); got != want {
			t.Errorf("%s = %q, want %q", name, got, want)
		}
	}
	if knob() {
		t.Error("a switch read at the start is still on")
	}
	if !envknob.NoLogsNoSupport() {
		t.Error("NoLogsNoSupport is off")
	}
	if log.Writer() != io.Discard {
		t.Error("Go's logger still writes")
	}
	for _, kv := range os.Environ() {
		if name, _, _ := strings.Cut(kv, "="); strings.HasPrefix(name, "TS_") &&
			name != "TS_NO_LOGS_NO_SUPPORT" && name != "TS_DISABLE_PORTMAPPER" {
			t.Errorf("%s is set", name)
		}
	}
}
