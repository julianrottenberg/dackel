//go:build tstest

package tsbridge

import (
	"tailscale.com/ipn"
	"tailscale.com/types/logger"
)

var (
	testControlURL string
	testLogf       logger.Logf
)

// SetTestControlURL makes the next Start use another control server. It exists only in
// builds with the tag tstest, which no release has.
func SetTestControlURL(url string) { testControlURL = url }

func controlURL() string {
	if testControlURL != "" {
		return testControlURL
	}
	return ipn.DefaultControlURL
}

func backendLogf() logger.Logf { return testLogf }
