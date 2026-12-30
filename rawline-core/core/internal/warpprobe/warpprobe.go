// Package warpprobe probes WARP endpoints with the WireGuard handshake of one stored profile.
//
// A scan of candidate endpoints can only answer the question the user has - does this address accept my WARP profile -
// by running that profile's handshake: the identity's static key, the endpoint's public key, the preshared key and the
// reserved header bytes of a WARP registration. A dialled TCP port, or a UDP packet with any reply, says nothing about
// the key. The package therefore builds the same Noise_IKpsk2 initiation the profile sends (see noise.go) and counts an
// endpoint as answering only when the peer returns a response that authenticates under that handshake.
//
// The probe never dials through the tunnel: the caller passes the control function of the running core's physical
// egress, and every socket is created with it.
package warpprobe

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"time"

	"github.com/sagernet/sing/common/control"
	"golang.org/x/crypto/curve25519"
)

const (
	// DefaultAttempts is how many handshakes one endpoint is probed with; an endpoint that drops the first initiation
	// often answers the second.
	DefaultAttempts = 3
	// MaxAttempts bounds what a request may ask for.
	MaxAttempts = 10
	// DefaultPort is the port of a WARP WireGuard endpoint when the profile's endpoint carries none.
	DefaultPort = 2408
	// DefaultTimeout is the wait for one response.
	DefaultTimeout = 1500 * time.Millisecond
)

// Identity is the WireGuard identity a probe handshakes with: the profile's own key pair, the endpoint's public key and
// the optional preshared key and reserved bytes of a WARP registration.
type Identity struct {
	privateKey    [32]byte
	publicKey     [32]byte
	peerPublicKey [32]byte
	presharedKey  [32]byte
	reserved      [3]byte
	// mac1Key is what the endpoint's own keyed hash of an initiation is computed with.
	mac1Key [32]byte
}

// IdentityJSON is the configuration one probe request carries. Keys are base64, the way a WireGuard configuration and
// the app's WARP settings write them; reserved is the three-byte header of a WARP registration, when it has one.
type IdentityJSON struct {
	PrivateKey   string `json:"privateKey"`
	PublicKey    string `json:"publicKey"`
	PresharedKey string `json:"presharedKey"`
	Reserved     []int  `json:"reserved"`
}

var (
	errInvalidTimeout = errors.New("warp probe timeout must be positive")
	errInvalidTarget  = errors.New("warp probe target is not a valid address")
)

// New decodes and validates an identity. It sends nothing: a malformed key fails here, before a scan starts.
func New(configJSON string) (*Identity, error) {
	var config IdentityJSON
	if err := json.Unmarshal([]byte(configJSON), &config); err != nil {
		return nil, fmt.Errorf("decode warp identity: %w", err)
	}
	identity := &Identity{}
	var err error
	if identity.privateKey, err = decodeKey("private key", config.PrivateKey); err != nil {
		return nil, err
	}
	clamp(&identity.privateKey)
	curve25519.ScalarBaseMult(&identity.publicKey, &identity.privateKey)
	if identity.peerPublicKey, err = decodeKey("peer public key", config.PublicKey); err != nil {
		return nil, err
	}
	if config.PresharedKey != "" {
		if identity.presharedKey, err = decodeKey("preshared key", config.PresharedKey); err != nil {
			return nil, err
		}
	}
	if len(config.Reserved) != 0 {
		if len(config.Reserved) != len(identity.reserved) {
			return nil, fmt.Errorf("warp reserved bytes: got %d, want 3", len(config.Reserved))
		}
		for index, value := range config.Reserved {
			if value < 0 || value > 0xff {
				return nil, fmt.Errorf("warp reserved byte %d: %d is not a byte", index, value)
			}
			identity.reserved[index] = byte(value)
		}
	}
	identity.mac1Key = blake2sSum([]byte(mac1Label), identity.peerPublicKey[:])
	// A peer key that the profile's key cannot be mixed with is refused here rather than turned into a probe that can
	// never authenticate: only a broken registration produces one.
	if _, err = sharedSecret(&identity.privateKey, &identity.peerPublicKey); err != nil {
		return nil, fmt.Errorf("warp identity: %w", err)
	}
	return identity, nil
}

func decodeKey(name, value string) (key [32]byte, err error) {
	if value == "" {
		return key, fmt.Errorf("warp identity: %s is empty", name)
	}
	decoded, decodeErr := base64.StdEncoding.DecodeString(value)
	if decodeErr != nil {
		decoded, decodeErr = base64.RawStdEncoding.DecodeString(value)
	}
	if decodeErr != nil {
		return key, fmt.Errorf("warp identity: %s is not base64: %w", name, decodeErr)
	}
	if len(decoded) != len(key) {
		return key, fmt.Errorf("warp identity: %s is %d bytes, want %d", name, len(decoded), len(key))
	}
	copy(key[:], decoded)
	return key, nil
}

// Prober handshakes with endpoints the way one profile does; it is safe for concurrent use.
type Prober struct {
	identity *Identity
}

// NewProber validates an identity and returns the prober that handshakes with it.
func NewProber(configJSON string) (*Prober, error) {
	identity, err := New(configJSON)
	if err != nil {
		return nil, err
	}
	return &Prober{identity: identity}, nil
}

// Result is what the attempts against one endpoint measured.
type Result struct {
	// Sent counts handshakes written to the endpoint, Answered the ones it answered.
	Sent     int
	Answered int
	// Median is the round trip of the answered handshakes.
	Median time.Duration
	// Err is the first error that was not a timeout, else the last timeout.
	Err error
}

// Probe handshakes with target attempts times, each waiting up to timeout for a response. controlFunc binds every
// socket to the caller's physical egress and is required: a nil control only means the OS routes, which inside the
// tunnel is not a measurement.
func (p *Prober) Probe(ctx context.Context, target netip.AddrPort, controlFunc control.Func, attempts int, timeout time.Duration) Result {
	var result Result
	if attempts <= 0 {
		attempts = DefaultAttempts
	}
	attempts = min(attempts, MaxAttempts)
	if timeout <= 0 {
		result.Err = errInvalidTimeout
		return result
	}
	var roundTrips []time.Duration
	for range attempts {
		if ctx.Err() != nil {
			break
		}
		attemptCtx, cancel := context.WithTimeout(ctx, timeout)
		roundTrip, err := p.handshake(attemptCtx, target, controlFunc)
		cancel()
		if err == nil {
			result.Sent++
			roundTrips = append(roundTrips, roundTrip)
			continue
		}
		// An attempt the run itself cut short measured nothing.
		if ctx.Err() != nil {
			break
		}
		result.Sent++
		if result.Err == nil || isTimeout(result.Err) {
			result.Err = err
		}
	}
	result.Answered = len(roundTrips)
	result.Median = median(roundTrips)
	return result
}

// handshake runs one initiation from a fresh socket and waits for the answer to it.
func (p *Prober) handshake(ctx context.Context, target netip.AddrPort, controlFunc control.Func) (time.Duration, error) {
	if !target.IsValid() {
		return 0, errInvalidTarget
	}
	dialer := net.Dialer{Control: controlFunc}
	conn, err := dialer.DialContext(ctx, "udp", target.String())
	if err != nil {
		return 0, err
	}
	defer conn.Close()
	if deadline, ok := ctx.Deadline(); ok {
		if err = conn.SetDeadline(deadline); err != nil {
			return 0, err
		}
	}
	// The deadline above covers the wait; the stop also ends a read when a scan is paused.
	stop := context.AfterFunc(ctx, func() { _ = conn.SetDeadline(time.Now()) })
	defer stop()

	packet, state, err := p.identity.initiation(time.Now())
	if err != nil {
		return 0, err
	}
	begin := time.Now()
	if _, err = conn.Write(packet); err != nil {
		return 0, err
	}
	buffer := make([]byte, 1024)
	for {
		n, readErr := conn.Read(buffer)
		if readErr != nil {
			return 0, readErr
		}
		if p.identity.verify(state, buffer[:n]) {
			return time.Since(begin), nil
		}
		// Something that does not answer this handshake is not an answer: wait for the real one until the deadline.
	}
}

func isTimeout(err error) bool {
	var netErr net.Error
	return errors.As(err, &netErr) && netErr.Timeout()
}

func median(values []time.Duration) time.Duration {
	if len(values) == 0 {
		return 0
	}
	sorted := make([]time.Duration, len(values))
	copy(sorted, values)
	for i := 1; i < len(sorted); i++ {
		for j := i; j > 0 && sorted[j] < sorted[j-1]; j-- {
			sorted[j], sorted[j-1] = sorted[j-1], sorted[j]
		}
	}
	middle := len(sorted) / 2
	if len(sorted)%2 == 1 {
		return sorted[middle]
	}
	return (sorted[middle-1] + sorted[middle]) / 2
}
