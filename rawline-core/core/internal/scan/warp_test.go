package scan

import (
	"bytes"
	"context"
	"encoding/base64"
	"net"
	"net/netip"
	"strings"
	"testing"
	"time"
)

func warpIdentityJSON(t *testing.T) string {
	t.Helper()
	private := base64.StdEncoding.EncodeToString(bytes.Repeat([]byte{0x01}, 32))
	peer := base64.StdEncoding.EncodeToString(bytes.Repeat([]byte{0x02}, 32))
	return `{"privateKey":"` + private + `","publicKey":"` + peer + `"}`
}

func silentUDPSocket(t *testing.T) netip.AddrPort {
	t.Helper()
	conn, err := net.ListenUDP("udp", netip.AddrPortFrom(netip.AddrFrom4([4]byte{127, 0, 0, 1}), 0))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = conn.Close() })
	return conn.LocalAddr().(*net.UDPAddr).AddrPort()
}

func TestWARPStaysSilentWhenTheEndpointDoesNotAnswer(t *testing.T) {
	session := testSession(t)
	target := silentUDPSocket(t)
	request := ProbeRequest{
		Spec:       loopbackSpec(int32(target.Port())),
		MaxTargets: 1,
		WARP: WARPOptions{
			Enabled:    true,
			ConfigJSON: warpIdentityJSON(t),
			Attempts:   2,
			Timeout:    100 * time.Millisecond,
		},
	}
	response, err := Probe(session.Context(), session, unboundEgress{}, request)
	if err != nil {
		t.Fatal(err)
	}
	if len(response.Results) != 1 {
		t.Fatalf("%+v", response)
	}
	result := response.Results[0]
	if result.Passed || result.FailedPhase != PhaseWARP || result.Error != "timeout" {
		t.Fatalf("%+v", result)
	}
	if result.Sent != 2 || result.Answered != 0 || result.HandshakeMs != 0 {
		t.Fatalf("%+v", result)
	}
	if result.ProbePort != target.Port() {
		t.Fatalf("probed port %d, want %d", result.ProbePort, target.Port())
	}
}

func TestWARPRejectsPacketsThatDoNotAnswerTheHandshake(t *testing.T) {
	session := testSession(t)
	conn, err := net.ListenUDP("udp", netip.AddrPortFrom(netip.AddrFrom4([4]byte{127, 0, 0, 1}), 0))
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	target := conn.LocalAddr().(*net.UDPAddr).AddrPort()
	// A response-shaped datagram that carries no authenticated answer: the size and the type alone must not pass.
	go func() {
		buffer := make([]byte, 1024)
		for {
			n, from, readErr := conn.ReadFromUDPAddrPort(buffer)
			if readErr != nil {
				return
			}
			if n < initiationSize {
				continue
			}
			junk := make([]byte, 92)
			junk[0] = 2
			_, _ = conn.WriteToUDPAddrPort(junk, from)
		}
	}()

	request := ProbeRequest{
		Spec:       loopbackSpec(int32(target.Port())),
		MaxTargets: 1,
		WARP: WARPOptions{
			Enabled:    true,
			ConfigJSON: warpIdentityJSON(t),
			Attempts:   1,
			Timeout:    150 * time.Millisecond,
		},
	}
	response, err := Probe(session.Context(), session, unboundEgress{}, request)
	if err != nil {
		t.Fatal(err)
	}
	if len(response.Results) != 1 {
		t.Fatalf("%+v", response)
	}
	result := response.Results[0]
	if result.Passed || result.Answered != 0 || result.FailedPhase != PhaseWARP {
		t.Fatalf("%+v", result)
	}
}

func TestWARPUsesTheProfilePortForAPortlessEntry(t *testing.T) {
	session := testSession(t)
	target := silentUDPSocket(t)
	request := ProbeRequest{
		Spec:       Spec{Entries: []Entry{{CIDR: "127.0.0.1"}}},
		MaxTargets: 1,
		WARP: WARPOptions{
			Enabled:      true,
			ConfigJSON:   warpIdentityJSON(t),
			Attempts:     1,
			Timeout:      100 * time.Millisecond,
			FallbackPort: int32(target.Port()),
		},
	}
	response, err := Probe(session.Context(), session, unboundEgress{}, request)
	if err != nil {
		t.Fatal(err)
	}
	if len(response.Results) != 1 {
		t.Fatalf("%+v", response)
	}
	if got := response.Results[0].ProbePort; got != target.Port() {
		t.Fatalf("probed port %d, want the profile's %d", got, target.Port())
	}
}

func TestWARPRefusesToRunWithOtherPhases(t *testing.T) {
	session := testSession(t)
	request := ProbeRequest{
		Spec:       loopbackSpec(2408),
		MaxTargets: 1,
		TCP:        TCPOptions{Enabled: true, Timeout: time.Second, Attempts: 1},
		WARP:       WARPOptions{Enabled: true, ConfigJSON: warpIdentityJSON(t), Attempts: 1, Timeout: time.Second},
	}
	_, err := Probe(session.Context(), session, unboundEgress{}, request)
	if err == nil || !strings.Contains(err.Error(), "warp handshake phase") {
		t.Fatalf("%v", err)
	}
}

func TestWARPNeedsTheProfileIdentity(t *testing.T) {
	session := testSession(t)
	request := ProbeRequest{
		Spec:       loopbackSpec(2408),
		MaxTargets: 1,
		WARP:       WARPOptions{Enabled: true, Attempts: 1, Timeout: time.Second},
	}
	if _, err := Probe(context.Background(), session, unboundEgress{}, request); err == nil {
		t.Fatal("a WARP scan without an identity was accepted")
	}
}
