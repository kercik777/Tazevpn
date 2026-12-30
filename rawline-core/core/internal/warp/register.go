package warp

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/pem"
	"net"
	"net/http"
	"strings"
	"time"

	E "github.com/sagernet/sing/common/exceptions"
)

const (
	TunnelWireGuard = "wireguard"
	TunnelMASQUE    = "masque"
)

const (
	defaultWireGuardEndpoint = "engage.cloudflareclient.com:2408"
	// The API hands out 162.159.198.1, which is a plain CDN edge on TCP, so HTTP/2 could never reach MASQUE there.
	masqueEndpoint = "162.159.198.2:443"
)

type Identity struct {
	DeviceID      string
	Token         string
	License       string
	IPv4          string
	IPv6          string
	PrivateKey    string
	PeerPublicKey string
	Endpoint      string
	Reserved      []byte
}

// TLSFragmentOptions apply to direct API calls only: through a proxy the ClientHello is the proxy outbound's to shape.
type TLSFragmentOptions struct {
	Fragment       bool
	RecordFragment bool
	FallbackDelay  string
}

func Register(ctx context.Context, tunnelType string, proxy string, apiHosts []string, fragment TLSFragmentOptions) (*Identity, error) {
	if tunnelType != TunnelWireGuard && tunnelType != TunnelMASQUE {
		return nil, E.New("unknown tunnel type: ", tunnelType)
	}
	apiClient, err := newClient(proxy, fragment)
	if err != nil {
		return nil, err
	}
	defer apiClient.Close()

	wgKey, err := GeneratePrivateKey()
	if err != nil {
		return nil, err
	}
	serial := make([]byte, 8)
	_, err = rand.Read(serial)
	if err != nil {
		return nil, err
	}
	apiHost, registered, err := apiClient.register(ctx, normalizeHosts(apiHosts), registerRequest{
		Key:          wgKey.PublicKey().String(),
		TOS:          time.Now().Format("2006-01-02T15:04:05.000-07:00"),
		Model:        "Android",
		SerialNumber: hex.EncodeToString(serial),
		OSVersion:    "",
		KeyType:      "curve25519",
		TunnelType:   TunnelWireGuard,
		Locale:       "en_US",
	})
	if err != nil {
		return nil, E.Cause(err, "register device")
	}
	if registered.ID == "" || registered.Token == "" {
		return nil, E.New("register device: missing id or token in response")
	}
	identity := &Identity{
		DeviceID: registered.ID,
		Token:    registered.Token,
		License:  registered.Account.License,
	}
	if tunnelType == TunnelMASQUE {
		err = enrollMASQUE(ctx, apiClient, apiHost, registered, identity)
	} else {
		err = fillWireGuard(registered, wgKey, identity)
	}
	if err != nil {
		return nil, err
	}
	return identity, nil
}

func fillWireGuard(registered *device, wgKey Key, identity *Identity) error {
	err := fillCommon(registered, identity)
	if err != nil {
		return err
	}
	reserved, err := base64.StdEncoding.DecodeString(registered.Config.ClientID)
	if err != nil {
		return E.Cause(err, "decode client_id")
	}
	identity.PrivateKey = wgKey.String()
	identity.PeerPublicKey = registered.Config.Peers[0].PublicKey
	// The literal address the API hands out, the way usque connects: a name would have to be resolved before the
	// tunnel is up, and the app's DNS is not there yet at that moment.
	identity.Endpoint = registered.Config.Peers[0].Endpoint.V4
	if identity.Endpoint == "" {
		identity.Endpoint = registered.Config.Peers[0].Endpoint.Host
	}
	if identity.Endpoint == "" {
		identity.Endpoint = defaultWireGuardEndpoint
	}
	identity.Reserved = reserved
	return nil
}

func enrollMASQUE(ctx context.Context, apiClient *client, apiHost string, registered *device, identity *Identity) error {
	privateKey, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return err
	}
	publicKeyDER, err := x509.MarshalPKIXPublicKey(&privateKey.PublicKey)
	if err != nil {
		return err
	}
	privateKeyDER, err := x509.MarshalECPrivateKey(privateKey)
	if err != nil {
		return err
	}
	enrolled, err := apiClient.call(ctx, apiHost, http.MethodPatch, "/reg/"+registered.ID, registered.Token, updateKeyRequest{
		Key:        base64.StdEncoding.EncodeToString(publicKeyDER),
		KeyType:    "secp256r1",
		TunnelType: TunnelMASQUE,
	})
	if err != nil {
		return E.Cause(err, "enroll MASQUE key")
	}
	err = fillCommon(enrolled, identity)
	if err != nil {
		return err
	}
	peerPublicKey, err := parsePeerPublicKey(enrolled.Config.Peers[0].PublicKey)
	if err != nil {
		return err
	}
	identity.PrivateKey = base64.StdEncoding.EncodeToString(privateKeyDER)
	identity.PeerPublicKey = peerPublicKey
	// The mask of a MASQUE config carries no address of its own now and then, so the device the same account was
	// registered as before the switch to `masque` is asked as well: it is the one the API gave a WARP address to.
	identity.Endpoint = masqueConnectEndpoint(deviceEndpoints(enrolled, registered)...)
	return nil
}

// deviceEndpoints lists the endpoint addresses a response hands out, V4 first: the literal address the tunnel dials.
func deviceEndpoints(devices ...*device) []string {
	var candidates []string
	for _, device := range devices {
		if device == nil || len(device.Config.Peers) == 0 {
			continue
		}
		candidates = append(candidates, device.Config.Peers[0].Endpoint.V4, device.Config.Peers[0].Endpoint.Host)
	}
	return candidates
}

// masqueConnectEndpoint is the address usque dials for MASQUE: the one the API hands out for this device, with the
// port the API leaves at zero replaced by 443. The hardcoded address stays as the last resort, since it is the one
// Cloudflare serves MASQUE over TCP on and answers no QUIC at all.
func masqueConnectEndpoint(candidates ...string) string {
	for _, candidate := range candidates {
		candidate = strings.TrimSpace(candidate)
		if candidate == "" {
			continue
		}
		if separator := strings.LastIndex(candidate, ":"); separator > 0 && !strings.Contains(candidate[separator:], "]") {
			candidate = candidate[:separator]
		}
		// A name would have to be resolved before the tunnel is up, and the app's DNS is not there yet: only the
		// literal address the API hands out is of use here.
		if net.ParseIP(strings.Trim(candidate, "[]")) == nil {
			continue
		}
		return net.JoinHostPort(strings.Trim(candidate, "[]"), "443")
	}
	return masqueEndpoint
}

func fillCommon(response *device, identity *Identity) error {
	addresses := response.Config.Interface.Addresses
	if addresses.V4 == "" && addresses.V6 == "" {
		return E.New("invalid response: missing interface addresses")
	}
	if len(response.Config.Peers) == 0 || response.Config.Peers[0].PublicKey == "" {
		return E.New("invalid response: missing peer public key")
	}
	identity.IPv4 = addresses.V4
	identity.IPv6 = addresses.V6
	return nil
}

func parsePeerPublicKey(content string) (string, error) {
	block, _ := pem.Decode([]byte(content))
	if block == nil {
		return "", E.New("invalid response: peer public key is not PEM")
	}
	publicKey, err := x509.ParsePKIXPublicKey(block.Bytes)
	if err != nil {
		return "", E.Cause(err, "parse peer public key")
	}
	if _, isECDSA := publicKey.(*ecdsa.PublicKey); !isECDSA {
		return "", E.New("invalid response: peer public key is not ECDSA")
	}
	return base64.StdEncoding.EncodeToString(block.Bytes), nil
}
