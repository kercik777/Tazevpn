package mobile

import (
	"context"
	"encoding/json"
	"errors"
	"net/netip"
	"slices"
	"time"

	"RawlineCore/internal/scan"

	"github.com/sagernet/sing/common/control"
)

// scanEgress binds probes to the running box's auto-detected physical interface. Refuse probes rather than let them
// fall through the app TUN when the box cannot provide a safe egress binding.
type scanEgress struct {
	instance *Instance
}

type scanProbeResultJSON struct {
	Address      string `json:"address"`
	Port         uint16 `json:"port"`
	Passed       bool   `json:"passed"`
	FailedPhase  string `json:"failedPhase"`
	Error        string `json:"error"`
	IcmpMs       int32  `json:"icmpMs"`
	TcpMs        int32  `json:"tcpMs"`
	TlsMs        int32  `json:"tlsMs"`
	HttpMs       int32  `json:"httpMs"`
	HttpStatus   int    `json:"httpStatus"`
	DnsMs        int32  `json:"dnsMs"`
	MaxQName     int32  `json:"maxQName"`
	UploadMtu    int32  `json:"uploadMtu"`
	DownloadMtu  int32  `json:"downloadMtu"`
	DnsStage     string `json:"dnsStage"`
	Sent         int32  `json:"sent"`
	Answered     int32  `json:"answered"`
	HandshakeMs  int32  `json:"handshakeMs"`
	ProbePort    uint16 `json:"probePort"`
	LocalFailure bool   `json:"localFailure"`
}

type scanProbeResponseJSON struct {
	Total          uint64                `json:"total"`
	NextCursor     uint64                `json:"nextCursor"`
	Aborted        bool                  `json:"aborted"`
	Results        []scanProbeResultJSON `json:"results"`
	SampledEntries int                   `json:"sampledEntries"`
	InvalidEntries int                   `json:"invalidEntries"`
}

type scanEventJSON struct {
	Seq       int64  `json:"seq"`
	Kind      string `json:"kind"`
	Phase     string `json:"phase"`
	Target    string `json:"target"`
	LatencyMs int32  `json:"latencyMs"`
	Error     string `json:"error"`
}

type scanQueryJSON struct {
	LastSeq    int64            `json:"lastSeq"`
	Probed     int64            `json:"probed"`
	ProbePassed int64           `json:"probePassed"`
	URLTested  int64            `json:"urlTested"`
	URLPassed  int64            `json:"urlPassed"`
	Events     []scanEventJSON  `json:"events"`
}

func (e scanEgress) Control() (control.Func, error) {
	if e.instance == nil || !e.instance.running() || e.instance.handle == nil {
		return nil, scan.ErrNoEgress
	}
	network := e.instance.handle.Network()
	if network == nil || network.InterfaceMonitor() == nil || network.InterfaceMonitor().DefaultInterface() == nil {
		return nil, scan.ErrNoEgress
	}
	bind := network.AutoDetectInterfaceFunc()
	if bind == nil {
		return nil, scan.ErrNoEgress
	}
	return bind, nil
}

func (e scanEgress) InterfaceFor(destination netip.Addr) *control.Interface {
	if e.instance == nil || !e.instance.running() || e.instance.handle == nil {
		return nil
	}
	network := e.instance.handle.Network()
	if network == nil {
		return nil
	}
	finder, monitor := network.InterfaceFinder(), network.InterfaceMonitor()
	if finder != nil && monitor != nil {
		if iface, err := finder.ByAddr(destination); err == nil && !slices.Contains(monitor.MyInterfaces(), iface.Name) {
			return iface
		}
		return monitor.DefaultInterface()
	}
	return nil
}

// ScanProbe runs one bounded chunk. requestJSON is the JSON encoding of internal/scan.ProbeRequest; timeout fields
// are time.Duration values in nanoseconds. A MaxTargets <= 0 request only counts targets and needs no live session.
func (i *Instance) ScanProbe(sessionID, requestJSON string) (string, error) {
	var request scan.ProbeRequest
	if err := json.Unmarshal([]byte(requestJSON), &request); err != nil {
		return "", err
	}
	var session *scan.Session
	ctx := context.Background()
	if request.MaxTargets > 0 {
		if len(sessionID) > 256 {
			return "", errors.New("scan session id is too long")
		}
		if i == nil || !i.running() {
			return "", errors.New("scan requires a running core instance")
		}
		acquired, release, err := scan.Acquire(sessionID)
		if err != nil {
			return "", err
		}
		defer release()
		session = acquired
		ctx = session.Context()
		stopOnInstanceClose := context.AfterFunc(i.handle.Context(), func() { scan.Stop(sessionID) })
		defer stopOnInstanceClose()
	}
	response, err := scan.Probe(ctx, session, scanEgress{instance: i}, request)
	if err != nil {
		return "", err
	}
	out := scanProbeResponseJSON{
		Total: response.Total, NextCursor: response.NextCursor, Aborted: response.Aborted,
		SampledEntries: response.SampledEntries, InvalidEntries: response.InvalidEntries,
		Results: make([]scanProbeResultJSON, 0, len(response.Results)),
	}
	for _, result := range response.Results {
		out.Results = append(out.Results, scanProbeResultJSON{
			Address: result.Addr.String(), Port: result.Port, Passed: result.Passed,
			FailedPhase: result.FailedPhase, Error: result.Error, IcmpMs: result.ICMPMs,
			TcpMs: result.TCPMs, TlsMs: result.TLSMs, HttpMs: result.HTTPMs,
			HttpStatus: result.HTTPStatus, DnsMs: result.DNSMs, MaxQName: result.MaxQName,
			UploadMtu: result.UploadMTU, DownloadMtu: result.DownloadMTU, DnsStage: result.DNSStage,
			Sent: result.Sent, Answered: result.Answered, HandshakeMs: result.HandshakeMs,
			ProbePort: result.ProbePort, LocalFailure: result.LocalFailure,
		})
	}
	data, err := json.Marshal(out)
	return string(data), err
}

// QueryScan returns session counters and the bounded event window after afterSeq as JSON.
func (i *Instance) QueryScan(sessionID string, afterSeq int64) (string, error) {
	if len(sessionID) > 256 {
		return "", errors.New("scan session id is too long")
	}
	if i == nil || !i.running() {
		return "", errors.New("scan requires a running core instance")
	}
	session := scan.Lookup(sessionID)
	if session == nil {
		return "{}", nil
	}
	events, lastSeq := session.Events(afterSeq)
	counters := session.Counters()
	out := scanQueryJSON{
		LastSeq: lastSeq, Probed: counters.Probed, ProbePassed: counters.ProbePassed,
		URLTested: counters.URLTested, URLPassed: counters.URLPassed,
		Events: make([]scanEventJSON, 0, len(events)),
	}
	for _, event := range events {
		out.Events = append(out.Events, scanEventJSON{
			Seq: event.Seq, Kind: event.Kind, Phase: event.Phase, Target: event.Target,
			LatencyMs: event.LatencyMs, Error: event.Error,
		})
	}
	data, err := json.Marshal(out)
	return string(data), err
}

// StopScan cancels a scan session. Subsequent probes with the same ID are refused by the core scan registry.
func (i *Instance) StopScan(sessionID string) {
	scan.Stop(sessionID)
}

// ScanCheckNetwork probes a small list of host:port targets from the running box's safe physical egress.
func (i *Instance) ScanCheckNetwork(targetsJSON string, timeoutMs int64) (string, error) {
	if i == nil || !i.running() {
		return "", errors.New("scan requires a running core instance")
	}
	var targets []string
	if err := json.Unmarshal([]byte(targetsJSON), &targets); err != nil {
		return "", err
	}
	if len(targets) == 0 || len(targets) > 16 {
		return "", errors.New("network check requires 1 to 16 targets")
	}
	timeoutMs = max(100, min(timeoutMs, 60_000))
	up, err := scan.CheckNetwork(context.Background(), scanEgress{instance: i}, targets, time.Duration(timeoutMs)*time.Millisecond)
	response := struct {
		Up    bool   `json:"up"`
		Error string `json:"error,omitempty"`
	}{Up: up}
	if err != nil {
		response.Error = err.Error()
	}
	data, marshalErr := json.Marshal(response)
	if marshalErr != nil {
		return "", marshalErr
	}
	return string(data), nil
}
