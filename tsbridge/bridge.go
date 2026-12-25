// Package tsbridge runs a Tailscale node inside the app and connects the app to the gate
// through it (docs/app/rules.md, NET-2 to NET-9).
//
// Kotlin sees the exported functions of this package and nothing else. They act on the
// process's one node and can be called from any thread. Start, Stop and Logout wait for
// the network, so not from the main thread.
package tsbridge

// bridge is the node and the proxy in front of it. The process has one.
type bridge struct {
	node  node
	proxy proxy
}

var theBridge = makeBridge()

func makeBridge() *bridge {
	b := new(bridge)
	b.proxy.dial = b.node.dialGate
	b.proxy.allowedHost = b.node.gateHost
	b.proxy.requestLimit, b.proxy.idleLimit, b.proxy.lingerLimit = requestLimit, idleLimit, lingerLimit
	return b
}

func (b *bridge) logout(timeoutMs int) error {
	b.proxy.close()
	return b.node.logout(timeoutMs)
}

// Start brings the node up and returns when it runs. Config.TagForNod requests
// tag:nod-app, and without it the node starts untagged.
//
// stateKey is the 32-byte key of the node's state file. Start copies what it needs, so the
// caller can overwrite it afterwards. authKey signs the node in without a browser, and is
// empty for a sign-in with one.
//
// The errors are told apart by their text:
//
//	needs-login        sign in at LoginURL. An empty LoginURL means that the control server
//	                   refused the sign-in with the auth key and the node is down: start
//	                   without it.
//	tags-refused       the control server refused the requested tag. Status carries its
//	                   message in errorMessage.
//	state-unreadable   stateKey does not decrypt the node's state
//	no-network         the phone is offline
//	timeout            Config.TimeoutMs ran out
//	internal           anything else, such as a second Start, or a Stop or Logout meanwhile
//
// With a LoginURL the node stays up, and Status tells when that changes.
// After the others it is gone, and Start can be called again.
func Start(c *Config, stateKey []byte, authKey string) error {
	if c == nil {
		return errInternal
	}
	return theBridge.node.start(&settings{*c, stateKey, authKey})
}

// Stop takes the node down, and the open tunnels with it. The proxy stays and answers 503.
func Stop() { theBridge.node.stop() }

// Logout signs the node out of the tailnet, takes it down and deletes its state, also while
// a Start is under way. The error "timeout" says that Tailscale could not be told, and
// "internal" that no node was signed in yet or something else failed. In both cases the
// tailnet may still list the node. The proxy closes in each case. The next ProxyEndpoint
// has another port and credential.
func Logout(timeoutMs int) error { return theBridge.logout(timeoutMs) }

// NetworkChanged tells the node that the phone's default network is another one.
func NetworkChanged() { theBridge.node.networkChanged() }

// Status describes the node as JSON:
//
//	{"backendState": "Running", "selfTags": [], "selfStableID": "", "selfNodeKey": "",
//	 "selfKeyExpiry": "", "magicDNSSuffix": "",
//	 "peers": [{"name": "", "stableID": "", "tailscaleIPs": [], "tags": [], "ownerLogin": ""}],
//	 "inboundRules": [{"sources": [], "ports": [], "protocols": []}],
//	 "errorMessage": ""}
//
// backendState is "Stopped" without a node. selfKeyExpiry is RFC 3339, or empty when the
// key does not expire. inboundRules are the rules that let another device connect to this
// node (NET-6). It is null while they are not known, which is not the same as none. The
// protocols are IP protocol numbers. An empty list stands for TCP, UDP and ICMP.
// errorMessage is the control server's message after a refused tag, and is omitted when
// there is none.
func Status() string { return theBridge.node.status() }

// LoginURL is where the owner signs the node in, or empty. While the node needs a sign-in
// and has no address for it yet, the call asks for one, so call again a moment later.
func LoginURL() string { return theBridge.node.loginURL() }

// LockStatus describes Tailnet Lock as JSON:
//
//	{"known": true, "enabled": true, "nodeSigned": true}
func LockStatus() string { return theBridge.node.lockStatus() }

// PinGate binds the running node to the gate's stable ID, right after the enrollment
// (NET-8). Later starts get it as Config.GateStableID. A pin cannot be changed: another
// one gives the error "internal".
func PinGate(stableID string) error { return theBridge.node.pinGate(stableID) }

// ProxyEndpoint is the port of the proxy on 127.0.0.1, or 0 if it could not be opened. It
// stays the same until Logout, whatever the node does.
func ProxyEndpoint() int { return theBridge.proxy.endpoint() }

// ProxyCredential is the password for the proxy's Basic authentication. The user is "nod".
func ProxyCredential() string { return theBridge.proxy.secret() }

// Counters counts what the proxy refused since the process started, as JSON:
//
//	{"method": 0, "target": 0, "credential": 0, "peerChanged": 0}
//
// peerChanged counts the tunnels refused because another node had the gate's name.
func Counters() string { return theBridge.proxy.countersJSON() }
