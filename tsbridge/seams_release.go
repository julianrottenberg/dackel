//go:build !tstest

package tsbridge

import (
	"tailscale.com/ipn"
	"tailscale.com/types/logger"
)

// controlURL is never empty: tsnet would then take it from TS_CONTROL_URL.
func controlURL() string { return ipn.DefaultControlURL }

func backendLogf() logger.Logf { return nil }
