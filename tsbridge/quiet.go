package tsbridge

import (
	"io"
	"log"
	"os"
	"strings"
	"sync"

	"tailscale.com/envknob"
	"tailscale.com/hostinfo"
)

// quietOnce runs quiet at the first start. Tailscale remembers most of these settings when
// it first reads them, so a later change would reach only some of them.
var quietOnce sync.Once

// quiet does what NET-3 asks for before a node starts.
func quiet() {
	// Tailscale takes a control server, keys, log targets and debug switches from the
	// environment. An app has no use for any of them.
	for _, kv := range os.Environ() {
		name, _, _ := strings.Cut(kv, "=")
		if strings.HasPrefix(name, "TS") || strings.HasPrefix(name, "TAILSCALE_") || name == "SSLKEYLOGFILE" {
			envknob.Setenv(name, "") // some were read when the process started
			os.Unsetenv(name)
		}
	}
	// Both features are left out of the build as well (omit-tags.txt).
	envknob.SetNoLogsNoSupport()
	envknob.Setenv("TS_DISABLE_PORTMAPPER", "true")

	// The system's roots alone. Go would also load those the user installed.
	os.Setenv("SSL_CERT_DIR", "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts")
	os.Setenv("SSL_CERT_FILE", "/nonexistent")

	hostinfo.SetOSVersion("android")
	hostinfo.SetDeviceModel("phone")

	// On Android, Go's logger writes to the system log.
	log.SetOutput(io.Discard)
}
