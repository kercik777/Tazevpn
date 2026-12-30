package warpprobe

// The WireGuard handshake a probe sends: Noise_IKpsk2 with the profile's own long-term key, the endpoint's public key
// and, when WARP handed one out, the preshared key. The constants and the order of the mixing follow wireguard-go
// (device/noise-protocol.go in third_party/wireguard-go), so an endpoint that accepts this initiation is answering the
// very handshake the profile would run - not a probe of its own invention.

import (
	"crypto/hmac"
	"crypto/rand"
	"encoding/binary"
	"errors"
	"hash"
	"time"

	"golang.org/x/crypto/blake2s"
	"golang.org/x/crypto/chacha20poly1305"
	"golang.org/x/crypto/curve25519"
)

const (
	noiseConstruction   = "Noise_IKpsk2_25519_ChaChaPoly_BLAKE2s"
	wireGuardIdentifier = "WireGuard v1 zx2c4 Jason@zx2c4.com"
	mac1Label           = "mac1----"

	messageInitiationType  = 1
	messageResponseType    = 2
	messageCookieReplyType = 3

	initiationSize  = 148
	responseSize    = 92
	cookieReplySize = 64

	// Fixed offsets of an initiation. The 4-byte type field carries a WARP profile's reserved bytes in its upper three
	// bytes, the way wireguard-go's bind writes them, and MAC1 covers everything before it.
	initiationReservedOffset  = 1
	initiationSenderOffset    = 4
	initiationEphemeralOffset = 8
	initiationStaticOffset    = initiationEphemeralOffset + 32
	initiationTimestampOffset = initiationStaticOffset + 48
	initiationMAC1Offset      = initiationTimestampOffset + 28

	// Fixed offsets of a response and of the receiver index a cookie reply starts with.
	responseSenderOffset    = 4
	responseReceiverOffset  = 8
	responseEphemeralOffset = 12
	responseEmptyOffset     = responseEphemeralOffset + 32
)

var zeroNonce [chacha20poly1305.NonceSize]byte

var (
	initialChainKey = blake2sSum([]byte(noiseConstruction))
	initialHash     = blake2sSum(initialChainKey[:], []byte(wireGuardIdentifier))
)

var errShortSharedSecret = errors.New("all-zero shared secret")

func blake2sSum(parts ...[]byte) (out [blake2s.Size]byte) {
	digest, _ := blake2s.New256(nil)
	for _, part := range parts {
		digest.Write(part)
	}
	digest.Sum(out[:0])
	return
}

// mac128 is the keyed BLAKE2s-128 of the handshake MACs.
func mac128(key, data []byte) (out [blake2s.Size128]byte) {
	digest, _ := blake2s.New128(key)
	digest.Write(data)
	digest.Sum(out[:0])
	return
}

// hmacBlake2s is the HMAC construction the key derivation of the handshake is specified with.
func hmacBlake2s(key []byte, parts ...[]byte) (out [blake2s.Size]byte) {
	newBlake2s := func() hash.Hash {
		digest, _ := blake2s.New256(nil)
		return digest
	}
	mac := hmac.New(newBlake2s, key)
	for _, part := range parts {
		mac.Write(part)
	}
	mac.Sum(out[:0])
	return
}

func kdf1(key, input []byte) (out [blake2s.Size]byte) {
	prk := hmacBlake2s(key, input)
	return hmacBlake2s(prk[:], []byte{0x1})
}

func kdf2(key, input []byte) (t0, t1 [blake2s.Size]byte) {
	prk := hmacBlake2s(key, input)
	t0 = hmacBlake2s(prk[:], []byte{0x1})
	t1 = hmacBlake2s(prk[:], t0[:], []byte{0x2})
	return
}

func kdf3(key, input []byte) (t0, t1, t2 [blake2s.Size]byte) {
	prk := hmacBlake2s(key, input)
	t0 = hmacBlake2s(prk[:], []byte{0x1})
	t1 = hmacBlake2s(prk[:], t0[:], []byte{0x2})
	t2 = hmacBlake2s(prk[:], t1[:], []byte{0x3})
	return
}

func mixHash(digest *[blake2s.Size]byte, data []byte) {
	*digest = blake2sSum(digest[:], data)
}

func mixKey(chainKey *[blake2s.Size]byte, data []byte) {
	*chainKey = kdf1(chainKey[:], data)
}

func clamp(scalar *[32]byte) {
	scalar[0] &= 248
	scalar[31] = (scalar[31] & 127) | 64
}

func sharedSecret(privateKey, publicKey *[32]byte) (secret [32]byte, err error) {
	curve25519.ScalarMult(&secret, privateKey, publicKey)
	if secret == ([32]byte{}) {
		return secret, errShortSharedSecret
	}
	return secret, nil
}

// tai64n is the 12-byte timestamp the peer checks for replay: TAI64N seconds, then nanoseconds at the resolution the
// protocol keeps.
func tai64n(now time.Time) (stamp [12]byte) {
	const base = uint64(0x400000000000000a)
	const whitenerMask = uint32(0x1000000 - 1)
	binary.BigEndian.PutUint64(stamp[:8], base+uint64(now.Unix()))
	binary.BigEndian.PutUint32(stamp[8:], uint32(now.Nanosecond())&^whitenerMask)
	return stamp
}

// handshakeState is what an initiation leaves behind: the transcript hash and chain key a response must continue, the
// ephemeral secret the peer's ephemeral key is mixed with, and the index the peer addresses its response to.
type handshakeState struct {
	hash      [blake2s.Size]byte
	chainKey  [blake2s.Size]byte
	ephemeral [32]byte
	sender    uint32
}

// initiation builds the 148-byte message the profile itself would send to this endpoint.
func (i *Identity) initiation(now time.Time) (packet []byte, state *handshakeState, err error) {
	var ephemeralPrivate [32]byte
	if _, err = rand.Read(ephemeralPrivate[:]); err != nil {
		return nil, nil, err
	}
	clamp(&ephemeralPrivate)
	var ephemeralPublic [32]byte
	curve25519.ScalarBaseMult(&ephemeralPublic, &ephemeralPrivate)

	state = &handshakeState{chainKey: initialChainKey, ephemeral: ephemeralPrivate}
	state.hash = initialHash
	mixHash(&state.hash, i.peerPublicKey[:])
	mixKey(&state.chainKey, ephemeralPublic[:])
	mixHash(&state.hash, ephemeralPublic[:])

	secret, err := sharedSecret(&ephemeralPrivate, &i.peerPublicKey)
	if err != nil {
		return nil, nil, err
	}
	chainKey, key := kdf2(state.chainKey[:], secret[:])
	state.chainKey = chainKey
	aead, err := chacha20poly1305.New(key[:])
	if err != nil {
		return nil, nil, err
	}
	static := aead.Seal(nil, zeroNonce[:], i.publicKey[:], state.hash[:])
	mixHash(&state.hash, static)

	secret, err = sharedSecret(&i.privateKey, &i.peerPublicKey)
	if err != nil {
		return nil, nil, err
	}
	chainKey, key = kdf2(state.chainKey[:], secret[:])
	state.chainKey = chainKey
	aead, err = chacha20poly1305.New(key[:])
	if err != nil {
		return nil, nil, err
	}
	stamp := tai64n(now)
	timestamp := aead.Seal(nil, zeroNonce[:], stamp[:], state.hash[:])
	mixHash(&state.hash, timestamp)

	var index [4]byte
	if _, err = rand.Read(index[:]); err != nil {
		return nil, nil, err
	}
	state.sender = binary.LittleEndian.Uint32(index[:])

	packet = make([]byte, initiationSize)
	packet[0] = messageInitiationType
	copy(packet[initiationReservedOffset:initiationReservedOffset+3], i.reserved[:])
	binary.LittleEndian.PutUint32(packet[initiationSenderOffset:], state.sender)
	copy(packet[initiationEphemeralOffset:], ephemeralPublic[:])
	copy(packet[initiationStaticOffset:], static)
	copy(packet[initiationTimestampOffset:], timestamp)
	mac1 := mac128(i.mac1Key[:], packet[:initiationMAC1Offset])
	copy(packet[initiationMAC1Offset:], mac1[:])
	return packet, state, nil
}

// verify reports whether a datagram answers this handshake: a response that decrypts under the state the initiation
// created, or a cookie reply addressed to it. A stray packet, a response for another index and a response that does
// not authenticate are not answers.
func (i *Identity) verify(state *handshakeState, packet []byte) bool {
	if len(packet) == cookieReplySize && packet[0] == messageCookieReplyType {
		return binary.LittleEndian.Uint32(packet[responseSenderOffset:]) == state.sender
	}
	if len(packet) != responseSize || packet[0] != messageResponseType {
		return false
	}
	if binary.LittleEndian.Uint32(packet[responseReceiverOffset:]) != state.sender {
		return false
	}
	var remoteEphemeral [32]byte
	copy(remoteEphemeral[:], packet[responseEphemeralOffset:responseEmptyOffset])
	digest := state.hash
	mixHash(&digest, remoteEphemeral[:])
	chainKey := kdf1(state.chainKey[:], remoteEphemeral[:])
	secret, err := sharedSecret(&state.ephemeral, &remoteEphemeral)
	if err != nil {
		return false
	}
	chainKey = kdf1(chainKey[:], secret[:])
	secret, err = sharedSecret(&i.privateKey, &remoteEphemeral)
	if err != nil {
		return false
	}
	chainKey = kdf1(chainKey[:], secret[:])
	_, tau, key := kdf3(chainKey[:], i.presharedKey[:])
	mixHash(&digest, tau[:])
	aead, err := chacha20poly1305.New(key[:])
	if err != nil {
		return false
	}
	_, err = aead.Open(nil, zeroNonce[:], packet[responseEmptyOffset:responseEmptyOffset+chacha20poly1305.Overhead], digest[:])
	return err == nil
}
