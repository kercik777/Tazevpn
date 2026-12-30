package warpprobe

import (
	"context"
	"crypto/rand"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"net"
	"net/netip"
	"testing"
	"time"

	"golang.org/x/crypto/chacha20poly1305"
	"golang.org/x/crypto/curve25519"
)

func testKeyPair(t *testing.T) (private, public [32]byte) {
	t.Helper()
	private, public, err := newKeyPair()
	if err != nil {
		t.Fatal(err)
	}
	return private, public
}

func newKeyPair() (private, public [32]byte, err error) {
	if _, err = rand.Read(private[:]); err != nil {
		return private, public, err
	}
	clamp(&private)
	curve25519.ScalarBaseMult(&public, &private)
	return private, public, nil
}

func base64Key(key [32]byte) string {
	return base64.StdEncoding.EncodeToString(key[:])
}

func testIdentityJSON(t *testing.T, private, peerPublic [32]byte, reserved []int) string {
	t.Helper()
	data, err := json.Marshal(IdentityJSON{
		PrivateKey: base64Key(private),
		PublicKey:  base64Key(peerPublic),
		Reserved:   reserved,
	})
	if err != nil {
		t.Fatal(err)
	}
	return string(data)
}

// peerOf is the server side of the handshake: it consumes an initiation the way wireguard-go's device does and builds
// the response the peer sends back. It is safe to use from a serving goroutine: errors are returned, not fatal.
type peerOf struct {
	private [32]byte
	public  [32]byte
}

// consume decrypts an initiation and returns the initiator's static key, the transcript hash and the chain key.
func (peer *peerOf) consume(packet []byte) (initiatorPublic, digest, chainKey [32]byte, err error) {
	if len(packet) != initiationSize {
		return initiatorPublic, digest, chainKey, errors.New("wrong initiation size")
	}
	if packet[0] != messageInitiationType {
		return initiatorPublic, digest, chainKey, errors.New("wrong initiation type")
	}
	var ephemeral [32]byte
	copy(ephemeral[:], packet[initiationEphemeralOffset:initiationStaticOffset])
	digest = initialHash
	mixHash(&digest, peer.public[:])
	mixHash(&digest, ephemeral[:])
	chainKey = kdf1(initialChainKey[:], ephemeral[:])

	secret, err := sharedSecret(&peer.private, &ephemeral)
	if err != nil {
		return initiatorPublic, digest, chainKey, err
	}
	chainKey, key := kdf2(chainKey[:], secret[:])
	aead, err := chacha20poly1305.New(key[:])
	if err != nil {
		return initiatorPublic, digest, chainKey, err
	}
	static := packet[initiationStaticOffset:initiationTimestampOffset]
	decrypted, err := aead.Open(nil, zeroNonce[:], static, digest[:])
	if err != nil {
		return initiatorPublic, digest, chainKey, err
	}
	copy(initiatorPublic[:], decrypted)
	mixHash(&digest, static)

	secret, err = sharedSecret(&peer.private, &initiatorPublic)
	if err != nil {
		return initiatorPublic, digest, chainKey, err
	}
	chainKey, key = kdf2(chainKey[:], secret[:])
	aead, err = chacha20poly1305.New(key[:])
	if err != nil {
		return initiatorPublic, digest, chainKey, err
	}
	timestamp := packet[initiationTimestampOffset:initiationMAC1Offset]
	if _, err = aead.Open(nil, zeroNonce[:], timestamp, digest[:]); err != nil {
		return initiatorPublic, digest, chainKey, err
	}
	mixHash(&digest, timestamp)
	return initiatorPublic, digest, chainKey, nil
}

// respond builds the 92-byte answer to a consumed initiation.
func (peer *peerOf) respond(digest, chainKey [32]byte, initiatorEphemeral, initiatorPublic [32]byte, receiver uint32) ([]byte, error) {
	responderPrivate, responderPublic, err := newKeyPair()
	if err != nil {
		return nil, err
	}
	mixHash(&digest, responderPublic[:])
	mixKey(&chainKey, responderPublic[:])
	secret, err := sharedSecret(&responderPrivate, &initiatorEphemeral)
	if err != nil {
		return nil, err
	}
	mixKey(&chainKey, secret[:])
	secret, err = sharedSecret(&responderPrivate, &initiatorPublic)
	if err != nil {
		return nil, err
	}
	mixKey(&chainKey, secret[:])
	var noPSK [32]byte
	_, tau, key := kdf3(chainKey[:], noPSK[:])
	mixHash(&digest, tau[:])
	aead, err := chacha20poly1305.New(key[:])
	if err != nil {
		return nil, err
	}
	packet := make([]byte, responseSize)
	packet[0] = messageResponseType
	binary.LittleEndian.PutUint32(packet[responseSenderOffset:], 0x11223344)
	binary.LittleEndian.PutUint32(packet[responseReceiverOffset:], receiver)
	copy(packet[responseEphemeralOffset:], responderPublic[:])
	aead.Seal(packet[responseEmptyOffset:responseEmptyOffset], zeroNonce[:], nil, digest[:])
	return packet, nil
}

func TestNewRejectsBrokenIdentities(t *testing.T) {
	private, peerPublic := testKeyPair(t)
	if _, err := New(testIdentityJSON(t, private, peerPublic, []int{1, 2, 3})); err != nil {
		t.Fatalf("a complete identity is refused: %v", err)
	}
	bad := map[string]string{
		"empty":          "",
		"not json":       "{",
		"private key":    `{"privateKey":"nope","publicKey":"` + base64Key(peerPublic) + `"}`,
		"short key":      `{"privateKey":"` + base64.StdEncoding.EncodeToString([]byte{1, 2, 3}) + `","publicKey":"` + base64Key(peerPublic) + `"}`,
		"missing peer":   `{"privateKey":"` + base64Key(private) + `"}`,
		"short reserved": testIdentityJSON(t, private, peerPublic, []int{1, 2}),
		"reserved byte":  testIdentityJSON(t, private, peerPublic, []int{1, 2, 300}),
	}
	for name, config := range bad {
		if _, err := New(config); err == nil {
			t.Errorf("%s: accepted", name)
		}
	}
}

func TestInitiationIsTheProfileHandshake(t *testing.T) {
	private, public := testKeyPair(t)
	peerPrivate, peerPublic := testKeyPair(t)
	identity, err := New(testIdentityJSON(t, private, peerPublic, []int{7, 8, 9}))
	if err != nil {
		t.Fatal(err)
	}
	packet, state, err := identity.initiation(time.Now())
	if err != nil {
		t.Fatal(err)
	}
	if len(packet) != initiationSize {
		t.Fatalf("initiation is %d bytes", len(packet))
	}
	if reserved := packet[initiationReservedOffset : initiationReservedOffset+3]; reserved[0] != 7 || reserved[1] != 8 || reserved[2] != 9 {
		t.Fatalf("reserved bytes are %v", reserved)
	}
	expectedMAC1 := mac128(identity.mac1Key[:], packet[:initiationMAC1Offset])
	if string(packet[initiationMAC1Offset:initiationMAC1Offset+16]) != string(expectedMAC1[:]) {
		t.Fatal("mac1 does not cover the initiation")
	}
	if mac2 := packet[initiationMAC1Offset+16:]; mac2[0] != 0 || mac2[15] != 0 {
		t.Fatalf("mac2 is %x", mac2)
	}

	peer := peerOf{private: peerPrivate, public: peerPublic}
	initiatorPublic, digest, chainKey, err := peer.consume(packet)
	if err != nil {
		t.Fatalf("the peer does not accept the initiation: %v", err)
	}
	if initiatorPublic != public {
		t.Fatal("the peer decrypts another static key than the profile's")
	}
	var initiatorEphemeral [32]byte
	copy(initiatorEphemeral[:], packet[initiationEphemeralOffset:initiationStaticOffset])
	response, err := peer.respond(digest, chainKey, initiatorEphemeral, initiatorPublic, state.sender)
	if err != nil {
		t.Fatal(err)
	}
	if !identity.verify(state, response) {
		t.Fatal("the prober rejects the peer's own response")
	}
	tampered := make([]byte, len(response))
	copy(tampered, response)
	tampered[responseEmptyOffset] ^= 0xff
	if identity.verify(state, tampered) {
		t.Fatal("a response that does not authenticate counts as an answer")
	}
	elsewhere := make([]byte, len(response))
	copy(elsewhere, response)
	binary.LittleEndian.PutUint32(elsewhere[responseReceiverOffset:], state.sender+1)
	if identity.verify(state, elsewhere) {
		t.Fatal("a response for another handshake counts as an answer")
	}
}

func TestProbeCountsOnlyRealAnswers(t *testing.T) {
	peerPrivate, peerPublic := testKeyPair(t)
	initiatorPrivate, _ := testKeyPair(t)
	identity, err := New(testIdentityJSON(t, initiatorPrivate, peerPublic, nil))
	if err != nil {
		t.Fatal(err)
	}
	conn, err := net.ListenUDP("udp", netip.AddrPortFrom(netip.AddrFrom4([4]byte{127, 0, 0, 1}), 0))
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	target := conn.LocalAddr().(*net.UDPAddr).AddrPort()

	peer := peerOf{private: peerPrivate, public: peerPublic}
	go func() {
		buffer := make([]byte, 1024)
		n, from, readErr := conn.ReadFromUDPAddrPort(buffer)
		if readErr != nil {
			return
		}
		packet := buffer[:n]
		var initiatorEphemeral [32]byte
		copy(initiatorEphemeral[:], packet[initiationEphemeralOffset:initiationStaticOffset])
		theirPublic, digest, chainKey, consumeErr := peer.consume(packet)
		if consumeErr != nil {
			return
		}
		response, respondErr := peer.respond(digest, chainKey, initiatorEphemeral, theirPublic,
			binary.LittleEndian.Uint32(packet[initiationSenderOffset:]))
		if respondErr != nil {
			return
		}
		_, _ = conn.WriteToUDPAddrPort(response, from)
	}()

	prober := &Prober{identity: identity}
	result := prober.Probe(context.Background(), target, nil, 1, 2*time.Second)
	if result.Answered != 1 || result.Sent != 1 || result.Err != nil {
		t.Fatalf("answered %d of %d: %v", result.Answered, result.Sent, result.Err)
	}
	if result.Median <= 0 {
		t.Fatalf("median round trip is %v", result.Median)
	}
}

func TestProbeSilentTargetTimesOut(t *testing.T) {
	private, _ := testKeyPair(t)
	_, peerPublic := testKeyPair(t)
	identity, err := New(testIdentityJSON(t, private, peerPublic, nil))
	if err != nil {
		t.Fatal(err)
	}
	conn, err := net.ListenUDP("udp", netip.AddrPortFrom(netip.AddrFrom4([4]byte{127, 0, 0, 1}), 0))
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()

	prober := &Prober{identity: identity}
	result := prober.Probe(context.Background(), conn.LocalAddr().(*net.UDPAddr).AddrPort(), nil, 2, 50*time.Millisecond)
	if result.Answered != 0 || result.Sent != 2 || !isTimeout(result.Err) {
		t.Fatalf("answered %d of %d: %v", result.Answered, result.Sent, result.Err)
	}
}
