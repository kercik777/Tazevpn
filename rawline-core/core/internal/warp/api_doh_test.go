package warp

import (
	"net"
	"strings"
	"testing"
)

func TestParseWarpDoHResponseFiltersNonPublicAnswers(t *testing.T) {
	body := `{"Status":0,"Answer":[` +
		`{"type":1,"data":"127.0.0.1"},` +
		`{"type":1,"data":"10.0.0.7"},` +
		`{"type":28,"data":"::1"},` +
		`{"type":1,"data":"1.1.1.1"},` +
		`{"type":28,"data":"2606:4700:4700::1111"},` +
		`{"type":5,"data":"api.example.test."},` +
		`{"type":1,"data":"not-an-ip"}]}`

	ips, err := parseWarpDoHResponse(strings.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	if len(ips) != 2 || ips[0].String() != "1.1.1.1" || ips[1].String() != "2606:4700:4700::1111" {
		t.Fatalf("unexpected accepted addresses: %v", ips)
	}
}

func TestIsUsablePublicIP(t *testing.T) {
	for _, value := range []string{"1.1.1.1", "2606:4700:4700::1111"} {
		if !isUsablePublicIP(net.ParseIP(value)) {
			t.Errorf("expected public address %s to be accepted", value)
		}
	}
	for _, value := range []string{"127.0.0.1", "10.0.0.1", "192.168.1.1", "169.254.1.1", "::1", "fd00::1", "fe80::1"} {
		if isUsablePublicIP(net.ParseIP(value)) {
			t.Errorf("expected non-public address %s to be rejected", value)
		}
	}
}

func TestParseWarpDoHResponseRejectsEmptyAndErrorAnswers(t *testing.T) {
	for _, body := range []string{
		`{"Status":0,"Answer":[{"type":1,"data":"127.0.0.1"}]}`,
		`{"Status":3,"Answer":[]}`,
	} {
		if ips, err := parseWarpDoHResponse(strings.NewReader(body)); err == nil {
			t.Errorf("expected an error, got addresses %v for %s", ips, body)
		}
	}
}
