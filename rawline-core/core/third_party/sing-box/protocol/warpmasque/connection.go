package warpmasque

import (
	"context"
	"crypto/ecdsa"
	"errors"
	"net"
	"net/netip"
	"strings"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/common/dialer"
	"github.com/sagernet/sing-box/common/tls"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	masquetransport "github.com/sagernet/sing-box/transport/warpmasque"
	"github.com/sagernet/sing-tun"
	"github.com/sagernet/sing-tun/gtcpip/header"
	"github.com/sagernet/sing/common/buf"
	E "github.com/sagernet/sing/common/exceptions"
	"github.com/sagernet/sing/common/json/badoption"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

// The anycast addresses Cloudflare serves WARP's MASQUE on, in the order usque races through them. The `.1` hosts
// answer over TCP with an ordinary CDN certificate instead of the enrolled one, so only HTTP/3 may use them.
var (
	http3CandidateAddresses = []string{"162.159.198.1", "162.159.198.2", "162.159.199.1", "162.159.199.2"}
	http2CandidateAddresses = []string{"162.159.198.2", "162.159.199.2"}
)

const (
	minReconnectDelay    = time.Second
	maxReconnectDelay    = time.Minute
	stableConnectionAge  = 30 * time.Second
	http3FallbackTimeout = 5 * time.Second
	packetBufferSlack    = 256
)

func (e *Endpoint) loop(done chan struct{}) {
	defer close(done)
	var reconnectDelay time.Duration
	for {
		ctx, cancel := context.WithCancel(e.loopContext)
		e.access.Lock()
		e.cancelConnect = cancel
		e.access.Unlock()
		connectionAge, err := e.serve(ctx)
		if e.loopContext.Err() != nil {
			cancel()
			return
		}
		if ctx.Err() != nil || errors.Is(err, net.ErrClosed) {
			e.logger.Debug(err)
		} else {
			e.logger.Error(err)
		}
		if connectionAge >= stableConnectionAge {
			reconnectDelay = 0
		}
		if reconnectDelay == 0 {
			reconnectDelay = minReconnectDelay
		} else {
			reconnectDelay = min(reconnectDelay*2, maxReconnectDelay)
		}
		timer := time.NewTimer(reconnectDelay)
		select {
		case <-ctx.Done():
			timer.Stop()
			reconnectDelay = 0
		case <-timer.C:
		}
		cancel()
		if e.loopContext.Err() != nil {
			return
		}
	}
}

func (e *Endpoint) serve(ctx context.Context) (time.Duration, error) {
	conn, err := e.connect(ctx)
	if err != nil {
		return 0, err
	}
	e.access.Lock()
	if ctx.Err() != nil {
		e.access.Unlock()
		conn.Close()
		return 0, ctx.Err()
	}
	e.setConnLocked(conn)
	e.access.Unlock()
	connectedAt := time.Now()
	err = e.readPackets(conn)
	e.access.Lock()
	if e.conn == conn {
		e.clearConnLocked()
	}
	e.access.Unlock()
	conn.Close()
	return time.Since(connectedAt), E.Cause(annotateError(err), "connection lost")
}

func (e *Endpoint) connect(ctx context.Context) (masquetransport.Conn, error) {
	useHTTP2 := e.preferHTTP2
	conn, err := e.dial(ctx, useHTTP2)
	if err == nil || !e.versionFallback || ctx.Err() != nil {
		return conn, err
	}
	e.logger.Warn(err, ", trying ", carrierName(!useHTTP2))
	conn, fallbackErr := e.dial(ctx, !useHTTP2)
	if fallbackErr != nil {
		return nil, E.Errors(err, fallbackErr)
	}
	e.preferHTTP2 = !useHTTP2
	return conn, nil
}

func (e *Endpoint) dial(ctx context.Context, useHTTP2 bool) (masquetransport.Conn, error) {
	conn, err := e.dialCarrier(ctx, useHTTP2)
	if err != nil {
		return nil, E.Cause(annotateError(err), "connect via ", carrierName(useHTTP2))
	}
	e.logger.Info("connected via ", carrierName(useHTTP2))
	return conn, nil
}

func (e *Endpoint) dialCarrier(ctx context.Context, useHTTP2 bool) (masquetransport.Conn, error) {
	tlsOptions, err := clientTLSOptions(e.tlsOptions, e.privateKey, e.privateKeyPEM, e.timeFunc())
	if err != nil {
		return nil, err
	}
	timeout := C.TCPTimeout
	if !useHTTP2 && e.versionFallback {
		// A silently dropped UDP path would otherwise hold back the HTTP/2 fallback for the whole handshake timeout.
		timeout = http3FallbackTimeout
	}
	addresses := e.candidateAddresses(useHTTP2)
	attemptTimeout := timeout
	if len(addresses) > 1 {
		// The addresses of one carrier are tried one after another, so the budget is shared between them.
		attemptTimeout = timeout / time.Duration(len(addresses))
		if attemptTimeout < minCarrierAttemptTimeout {
			attemptTimeout = minCarrierAttemptTimeout
		}
	}
	// The whole carrier shares one budget, so a list of addresses can never turn into a longer wait than the single
	// one it replaces: the floor above only decides how that budget is split.
	budgetCtx, cancelBudget := context.WithTimeout(ctx, timeout)
	defer cancelBudget()
	var lastErr error
	for _, address := range addresses {
		attemptCtx, cancelAttempt := context.WithTimeout(budgetCtx, attemptTimeout)
		e.logger.Debug("dial ", carrierName(useHTTP2), " at ", address)
		conn, err := e.dialAddress(attemptCtx, useHTTP2, address, tlsOptions)
		cancelAttempt()
		if err == nil {
			// The log names the address that actually answered, not the one the API handed out.
			e.logger.Info(carrierName(useHTTP2), " answered at ", address)
			// The address that answered is the one the next connection starts with.
			e.access.Lock()
			if useHTTP2 {
				e.http2Addr = address
			} else {
				e.http3Addr = address
			}
			e.access.Unlock()
			return conn, nil
		}
		lastErr = err
		if ctx.Err() != nil || budgetCtx.Err() != nil {
			break
		}
	}
	if lastErr == nil {
		lastErr = budgetCtx.Err()
	}
	if lastErr == nil {
		lastErr = ctx.Err()
	}
	return nil, lastErr
}

// dialAddress connects one carrier to one address. The TLS config is built per attempt, so a handshake that failed
// leaves nothing behind for the next one.
func (e *Endpoint) dialAddress(ctx context.Context, useHTTP2 bool, address M.Socksaddr, tlsOptions option.OutboundTLSOptions) (masquetransport.Conn, error) {
	if useHTTP2 {
		tlsConfig, err := tls.NewClient(e.ctx, e.logger, e.serverName, tlsOptions)
		if err != nil {
			return nil, err
		}
		return masquetransport.DialHTTP2(ctx, e.loopContext, e.outboundDialer, address, tlsConfig, e.h2Transport)
	}
	tlsConfig, err := tls.NewSTDClient(e.ctx, e.logger, e.serverName, tlsOptions)
	if err != nil {
		return nil, err
	}
	stdConfig, err := tlsConfig.STDConfig()
	if err != nil {
		return nil, err
	}
	packetConn, serverAddr, err := e.listenPacket(ctx, address)
	if err != nil {
		return nil, err
	}
	// The local address is the one thing a silent network never tells: no packet leaves the socket when the port
	// was never allocated, and every packet leaves when it was.
	e.logger.Debug("dial ", carrierName(false), " from ", packetConn.LocalAddr())
	return masquetransport.DialHTTP3(ctx, packetConn, serverAddr, stdConfig, e.quicConfig)
}

// candidateAddresses lists the addresses one carrier is tried on: the one it reached last time, then the rest of
// Cloudflare's anycast addresses, then the endpoint the API handed out. A carrier that drops one address leaves the
// others, which is how usque keeps a tunnel up where a single anycast address is filtered.
func (e *Endpoint) candidateAddresses(useHTTP2 bool) []M.Socksaddr {
	primary := e.http3Addr
	names := http3CandidateAddresses
	if useHTTP2 {
		primary = e.http2Addr
		names = http2CandidateAddresses
	}
	addresses := make([]M.Socksaddr, 0, len(names)+2)
	seen := make(map[string]bool, len(names)+2)
	add := func(candidate M.Socksaddr) {
		key := candidate.String()
		if seen[key] {
			return
		}
		seen[key] = true
		addresses = append(addresses, candidate)
	}
	add(primary)
	for _, name := range names {
		add(M.ParseSocksaddrHostPort(name, primary.Port))
	}
	add(e.serverAddr)
	return addresses
}

// listenPacket resolves the server itself: the resolve dialer would hide the socket behind a NAT wrapper.
func (e *Endpoint) listenPacket(ctx context.Context, address M.Socksaddr) (net.PacketConn, M.Socksaddr, error) {
	if !address.IsDomain() {
		packetConn, err := e.outboundDialer.ListenPacket(ctx, address)
		return packetConn, address, err
	}
	var queryOptions adapter.DNSQueryOptions
	if resolveDialer, isResolveDialer := e.outboundDialer.(dialer.ResolveDialer); isResolveDialer {
		queryOptions = resolveDialer.QueryOptions()
	}
	addresses, err := e.dnsRouter.Lookup(log.ContextWithOverrideLevel(ctx, log.LevelDebug), address.Fqdn, queryOptions)
	if err != nil {
		return nil, M.Socksaddr{}, err
	}
	packetConn, dialed, err := N.ListenSerial(ctx, e.outboundDialer, address, addresses)
	if err != nil {
		return nil, M.Socksaddr{}, err
	}
	return packetConn, M.SocksaddrFrom(dialed, address.Port), nil
}

func clientTLSOptions(tlsOptions option.OutboundTLSOptions, privateKey *ecdsa.PrivateKey, privateKeyPEM string, now time.Time) (option.OutboundTLSOptions, error) {
	certificate, err := newClientCertificate(privateKey, now)
	if err != nil {
		return option.OutboundTLSOptions{}, E.Cause(err, "create client certificate")
	}
	tlsOptions.ClientCertificate = badoption.Listable[string]{certificate}
	tlsOptions.ClientKey = badoption.Listable[string]{privateKeyPEM}
	return tlsOptions, nil
}

func (e *Endpoint) readPackets(conn masquetransport.Conn) error {
	packetBuffers := make([]*buf.Buffer, 1)
	for {
		headroom := e.device.FrontHeadroom()
		packetBuffer := buf.NewSize(headroom + int(e.mtu) + packetBufferSlack)
		packetBuffer.Resize(headroom, 0)
		err := conn.ReadPacket(packetBuffer)
		if err != nil {
			packetBuffer.Release()
			return err
		}
		packetBuffers[0] = packetBuffer
		err = e.device.WriteInboundBuffers(packetBuffers)
		buf.ReleaseMulti(packetBuffers)
		if err != nil {
			e.logger.Debug(E.Cause(err, "write packet to device"))
		}
	}
}

func (e *Endpoint) currentConn() masquetransport.Conn {
	e.access.Lock()
	defer e.access.Unlock()
	return e.conn
}

func (e *Endpoint) setConnLocked(conn masquetransport.Conn) {
	e.conn = conn
	close(e.ready)
}

func (e *Endpoint) clearConnLocked() {
	if e.conn == nil {
		return
	}
	e.conn = nil
	e.ready = make(chan struct{})
}

// Best effort: a packet sent before the carrier is up is dropped, costing a TCP retransmit backoff.
func (e *Endpoint) waitReady(ctx context.Context) {
	e.access.Lock()
	ready := e.ready
	e.access.Unlock()
	timer := time.NewTimer(C.TCPConnectTimeout)
	defer timer.Stop()
	select {
	case <-ready:
	case <-ctx.Done():
	case <-e.loopContext.Done():
	case <-timer.C:
	}
}

func (e *Endpoint) WritePackets(packets [][]byte) error {
	err := e.ensureStarted()
	if err != nil {
		return err
	}
	conn := e.currentConn()
	if conn == nil {
		return E.New("endpoint is not ready yet")
	}
	for _, packet := range packets {
		err := e.writePacket(conn, packet)
		if err != nil {
			return err
		}
	}
	return nil
}

func (e *Endpoint) writePacketBuffers(packetBuffers []*buf.Buffer) error {
	defer buf.ReleaseMulti(packetBuffers)
	conn := e.currentConn()
	if conn == nil {
		return nil
	}
	for _, packetBuffer := range packetBuffers {
		if e.writePacket(conn, packetBuffer.Bytes()) != nil {
			return nil
		}
	}
	return nil
}

func (e *Endpoint) writePacket(conn masquetransport.Conn, packet []byte) error {
	err := conn.WritePacket(packet)
	if err == nil {
		return nil
	}
	var tooLargeErr *masquetransport.PacketTooLargeError
	if errors.As(err, &tooLargeErr) {
		e.replyPacketTooBig(packet, tooLargeErr.MTU)
		return nil
	}
	e.access.Lock()
	isCurrent := e.conn == conn
	if isCurrent {
		e.clearConnLocked()
	}
	e.access.Unlock()
	if isCurrent {
		e.logger.Error(E.Cause(err, "write packet"))
		conn.Close()
	}
	return err
}

// replyPacketTooBig makes the sender shrink its packets, as a router would. Dropping the packet silently makes TCP
// retransmit the same segment until the connection stalls.
func (e *Endpoint) replyPacketTooBig(packet []byte, mtu int) {
	minimumMTU := header.IPv4MinimumProcessableDatagramSize
	if header.IPVersion(packet) == header.IPv6Version {
		minimumMTU = header.IPv6MinimumMTU
	}
	if mtu < minimumMTU {
		// The sender cannot go below the protocol minimum; path MTU discovery may still raise the limit.
		e.logger.Debug("drop packet: carrier fits only ", mtu, " bytes")
		return
	}
	headroom := e.device.FrontHeadroom()
	reply, built := tun.BuildICMPError(packet, tun.ICMPErrorPacketTooBig, netip.Addr{}, uint32(mtu), headroom)
	if !built {
		return
	}
	replyBuffer := buf.As(reply)
	replyBuffer.Advance(headroom)
	err := e.device.WriteInboundBuffers([]*buf.Buffer{replyBuffer})
	if err != nil {
		e.logger.Debug(E.Cause(err, "write packet too big"))
	}
}

func annotateError(err error) error {
	if err != nil && strings.Contains(err.Error(), "tls: access denied") {
		return E.Cause(err, "private key is not enrolled or was revoked")
	}
	return err
}

func carrierName(useHTTP2 bool) string {
	if useHTTP2 {
		return "HTTP/2"
	}
	return "HTTP/3"
}
