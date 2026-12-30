package scan

import (
	"context"
	"errors"
	"net/netip"
	"time"

	"RawlineCore/internal/warpprobe"
)

// WARPOptions is the WARP handshake phase: the identity of one stored WARP profile and the policy of its attempts.
// ConfigJSON is the wireguard identity of that profile (see warpprobe.IdentityJSON); a scan without one is refused,
// because a port check is not a WARP handshake.
type WARPOptions struct {
	Enabled    bool
	ConfigJSON string
	Attempts   int
	Timeout    time.Duration
	// FallbackPort is the port of the profile's endpoint, used for a list entry that carries none.
	FallbackPort int32
}

const (
	defaultWARPAttempts = warpprobe.DefaultAttempts
	maxWARPAttempts     = warpprobe.MaxAttempts
	defaultWARPPort     = warpprobe.DefaultPort
)

var (
	// The WARP phase answers one question - does this endpoint accept this profile's handshake - so a reachability
	// phase next to it would only add a second, weaker verdict to the same result.
	errWARPConflict  = errors.New("the warp handshake phase cannot run together with the dns, icmp, tcp or http phases")
	errNoWARPAnswer  = errors.New("no handshake answer")
	errEmptyWARPIdentity = errors.New("the warp handshake phase needs the profile's identity")
)

type warpPlan struct {
	prober       *warpprobe.Prober
	attempts     int
	timeout      time.Duration
	fallbackPort int32
}

func newWARPPlan(options WARPOptions) (*warpPlan, error) {
	if options.ConfigJSON == "" {
		return nil, errEmptyWARPIdentity
	}
	prober, err := warpprobe.NewProber(options.ConfigJSON)
	if err != nil {
		return nil, err
	}
	attempts := options.Attempts
	if attempts <= 0 {
		attempts = defaultWARPAttempts
	}
	return &warpPlan{
		prober:       prober,
		attempts:     min(attempts, maxWARPAttempts),
		timeout:      clampTimeout(options.Timeout, warpprobe.DefaultTimeout),
		fallbackPort: options.FallbackPort,
	}, nil
}

// warpPort is the port an entry is probed on: its own, else the profile endpoint's, else WARP's default.
func (p *warpPlan) warpPort(port uint16) uint16 {
	if port != 0 {
		return port
	}
	if p.fallbackPort >= 1 && p.fallbackPort <= 0xffff {
		return uint16(p.fallbackPort)
	}
	return defaultWARPPort
}

func (r *probeRun) warpTarget(ctx context.Context, target Target) Result {
	result := Result{Addr: target.Addr, Port: target.Port}
	port := r.plan.warp.warpPort(target.Port)
	result.ProbePort = port
	display := DisplayTarget(target.Addr, port)
	controlFunc, err := r.egress.Control()
	if err != nil {
		return r.fail(ctx, &result, PhaseWARP, display, err)
	}
	r.session.emit(EventStart, PhaseWARP, display, 0, "")
	outcome := r.plan.warp.prober.Probe(ctx, netip.AddrPortFrom(target.Addr, port), controlFunc,
		r.plan.warp.attempts, r.plan.warp.timeout)
	result.Sent = int32(outcome.Sent)
	result.Answered = int32(outcome.Answered)
	if outcome.Answered == 0 {
		if outcome.Err == nil {
			outcome.Err = errNoWARPAnswer
		}
		return r.fail(ctx, &result, PhaseWARP, display, outcome.Err)
	}
	result.HandshakeMs = int32(outcome.Median.Milliseconds())
	r.session.emit(EventOK, PhaseWARP, display, outcome.Median, "")
	result.Passed = true
	return result
}
