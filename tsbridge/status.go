package tsbridge

import (
	"cmp"
	"context"
	"encoding/json"
	"fmt"
	"slices"
	"strings"
	"time"

	"tailscale.com/ipn"
	"tailscale.com/ipn/ipnstate"
	"tailscale.com/tailcfg"
)

type nodeStatus struct {
	BackendState   string        `json:"backendState"`
	SelfTags       []string      `json:"selfTags"`
	SelfStableID   string        `json:"selfStableID"`
	SelfNodeKey    string        `json:"selfNodeKey"`
	SelfKeyExpiry  string        `json:"selfKeyExpiry"`
	MagicDNSSuffix string        `json:"magicDNSSuffix"`
	Peers          []peerStatus  `json:"peers"`
	InboundRules   []inboundRule `json:"inboundRules"` // null while not known
	ErrorMessage   string        `json:"errorMessage,omitempty"`
}

type peerStatus struct {
	Name         string   `json:"name"`
	StableID     string   `json:"stableID"`
	TailscaleIPs []string `json:"tailscaleIPs"`
	Tags         []string `json:"tags"`
	OwnerLogin   string   `json:"ownerLogin"`
}

type inboundRule struct {
	Sources   []string `json:"sources"`
	Ports     []string `json:"ports"`
	Protocols []int    `json:"protocols"`
}

type lockStatus struct {
	Known      bool `json:"known"`
	Enabled    bool `json:"enabled"`
	NodeSigned bool `json:"nodeSigned"`
}

func (n *node) status() string {
	out := nodeStatus{BackendState: ipn.Stopped.String(), SelfTags: []string{}, Peers: []peerStatus{}}
	n.mu.Lock()
	out.ErrorMessage = n.lastTagError
	n.mu.Unlock()
	if r := n.current(); r != nil {
		ctx, cancel := context.WithTimeout(context.Background(), queryTimeout)
		defer cancel()
		if status, err := r.lc.Status(ctx); err == nil {
			out.fill(status)
			if rules, err := r.lc.DebugPacketFilterRules(ctx); err == nil {
				out.InboundRules = inbound(rules)
			}
		}
	}
	return toJSON(out)
}

func (out *nodeStatus) fill(s *ipnstate.Status) {
	out.BackendState = s.BackendState
	if s.CurrentTailnet != nil {
		out.MagicDNSSuffix = s.CurrentTailnet.MagicDNSSuffix
	}
	if self := s.Self; self != nil {
		out.SelfStableID = string(self.ID)
		if !self.PublicKey.IsZero() {
			out.SelfNodeKey = self.PublicKey.String()
		}
		if self.KeyExpiry != nil && !self.KeyExpiry.IsZero() {
			out.SelfKeyExpiry = self.KeyExpiry.UTC().Format(time.RFC3339)
		}
		out.SelfTags = tagsOf(self)
	}
	for _, p := range s.Peer {
		peer := peerStatus{
			Name:         strings.TrimSuffix(p.DNSName, "."),
			StableID:     string(p.ID),
			TailscaleIPs: []string{},
			Tags:         tagsOf(p),
			OwnerLogin:   s.User[p.UserID].LoginName,
		}
		for _, ip := range p.TailscaleIPs {
			peer.TailscaleIPs = append(peer.TailscaleIPs, ip.String())
		}
		out.Peers = append(out.Peers, peer)
	}
	// Status has them in a map. The app stores a hash of what it shows (NET-6).
	slices.SortFunc(out.Peers, func(a, b peerStatus) int {
		return cmp.Or(cmp.Compare(a.Name, b.Name), cmp.Compare(a.StableID, b.StableID))
	})
}

func tagsOf(p *ipnstate.PeerStatus) []string {
	if p.Tags == nil {
		return []string{}
	}
	return append([]string{}, p.Tags.AsSlice()...)
}

// inbound keeps the rules that let another device open a connection to this node. A rule
// without ports only grants capabilities.
func inbound(rules []tailcfg.FilterRule) []inboundRule {
	out := []inboundRule{}
	for _, rule := range rules {
		if len(rule.DstPorts) == 0 {
			continue
		}
		in := inboundRule{
			Sources:   append([]string{}, rule.SrcIPs...),
			Ports:     []string{},
			Protocols: append([]int{}, rule.IPProto...),
		}
		for _, dst := range rule.DstPorts {
			ports := fmt.Sprint(dst.Ports.First)
			if dst.Ports.Last != dst.Ports.First {
				ports = fmt.Sprintf("%d-%d", dst.Ports.First, dst.Ports.Last)
			}
			in.Ports = append(in.Ports, dst.IP+":"+ports)
		}
		out = append(out, in)
	}
	return out
}

func (n *node) loginURL() string {
	r := n.current()
	if r == nil {
		return ""
	}
	ctx, cancel := context.WithTimeout(context.Background(), queryTimeout)
	defer cancel()
	status, err := r.lc.StatusWithoutPeers(ctx)
	if err != nil || status.BackendState != ipn.NeedsLogin.String() {
		return ""
	}
	if status.AuthURL == "" {
		r.lc.StartLoginInteractive(ctx)
	}
	return status.AuthURL
}

func (n *node) lockStatus() string {
	var out lockStatus
	if r := n.current(); r != nil {
		ctx, cancel := context.WithTimeout(context.Background(), queryTimeout)
		defer cancel()
		// NodeKey is empty until the tailnet has answered.
		if lock, err := r.lc.TailnetLockStatus(ctx); err == nil && lock.NodeKey != nil {
			out = lockStatus{Known: true, Enabled: lock.Enabled, NodeSigned: lock.NodeKeySigned}
		}
	}
	return toJSON(out)
}

func toJSON(v any) string {
	b, err := json.Marshal(v)
	if err != nil {
		return "{}"
	}
	return string(b)
}
