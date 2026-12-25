package tsbridge

import (
	_ "tailscale.com/feature/androidbin"
	"tailscale.com/net/netmon"
)

// findNetwork asks for the phone's route to the internet, as Tailscale does on its own
// later, and tells Tailscale that its interface is the default one (NET-2).
func findNetwork() error {
	list, ok := netmon.HookInterfacesFallback.GetOk()
	if !ok {
		return errInternal
	}
	found, err := list()
	if err != nil || len(found) == 0 {
		return errNoNetwork
	}
	netmon.UpdateLastKnownDefaultRouteInterface(found[0].Name)
	return nil
}
