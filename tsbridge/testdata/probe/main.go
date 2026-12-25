// Command probe links all of tsbridge, for release_test.go to look at its symbols.
package main

import "nodandroid/tsbridge"

func main() {
	if err := tsbridge.Start(tsbridge.NewConfig(), nil, ""); err != nil {
		println(err.Error(), tsbridge.Status(), tsbridge.LoginURL(), tsbridge.LockStatus())
	}
	println(tsbridge.ProxyEndpoint(), len(tsbridge.ProxyCredential()), tsbridge.Counters(), tsbridge.PinGate("n") != nil)
	tsbridge.NetworkChanged()
	tsbridge.Logout(1000)
	tsbridge.Stop()
}
