"""Patches a private copy of sing-box so that it keeps X25519MLKEM768 in the REALITY ClientHello.

REALITY servers since Xray 26.7 refuse a ClientHello without an X25519MLKEM768 key share before the
X25519 one; sing-box's client removed it. With both shares, as the uTLS fingerprints send them, old
servers take the X25519 share and new ones accept the hello. The vendored module and core/go.mod's
replace target stay untouched: a patched copy goes to core/.rawline/sing-box.
Run from core/ with `--in-place` (the Android build): go.mod is edited to point at the copy.
"""
import os
import re
import shutil
import stat
import subprocess
import sys
from pathlib import Path

MODULE = 'github.com/sagernet/sing-box'
FILTER = '''\tfor _, extension := range uConn.Extensions {
\t\tif ce, ok := extension.(*utls.SupportedCurvesExtension); ok {
\t\t\tce.Curves = common.Filter(ce.Curves, func(curveID utls.CurveID) bool {
\t\t\t\treturn curveID != utls.X25519MLKEM768
\t\t\t})
\t\t}
\t\tif ks, ok := extension.(*utls.KeyShareExtension); ok {
\t\t\tks.KeyShares = common.Filter(ks.KeyShares, func(share utls.KeyShare) bool {
\t\t\t\treturn share.Group != utls.X25519MLKEM768
\t\t\t})
\t\t}
\t}
'''


def replace_once(path, replacements):
    text = path.read_text(encoding='utf-8')
    for old, new in replacements:
        assert text.count(old) == 1, f'{path.name} changed: {old!r}'
        text = text.replace(old, new)
    path.write_text(text, encoding='utf-8', newline='\n')


def patch_auto_selection(module):
    replace_once(module / 'protocol/group/urltest.go', [
        ('\tgroup                        *URLTestGroup\n',
         '\tgroup                        *URLTestGroup\n\timmediateSelection           bool\n'),
        ('\t\ts.group = group\n',
         '\t\tif s.immediateSelection {\n\t\t\tgroup.tolerance = 0\n\t\t}\n\t\ts.group = group\n'),
        ('func (s *URLTest) Selected(network string) adapter.Outbound {\n',
         '''// EnableImmediateSelection makes each new flow use the best available sample.
// Call before the URL test starts; normal URL-test groups retain the upstream tolerance.
func (s *URLTest) EnableImmediateSelection() { s.immediateSelection = true }

func (s *URLTest) Selected(network string) adapter.Outbound {
	if s.group == nil {
		return nil
	}
	if s.immediateSelection {
		s.group.updateAccess.Lock()
		defer s.group.updateAccess.Unlock()
		member, _ := s.group.Select(network)
		return member
	}
'''),
        ('''	var outbound adapter.Outbound
	switch N.NetworkName(network) {
	case N.NetworkTCP:
		outbound = s.group.selectedOutboundTCP
	case N.NetworkUDP:
		outbound = s.group.selectedOutboundUDP
	default:
		return nil, E.Extend(N.ErrUnknownNetwork, network)
	}
	if outbound == nil {
		outbound, _ = s.group.Select(network)
	}
''', '''	name := N.NetworkName(network)
	if name != N.NetworkTCP && name != N.NetworkUDP {
		return nil, E.Extend(N.ErrUnknownNetwork, network)
	}
	outbound := s.Selected(name)
'''),
        ('''	outbound := s.group.selectedOutboundUDP
	if outbound == nil {
		outbound, _ = s.group.Select(N.NetworkUDP)
	}
''', '\toutbound := s.Selected(N.NetworkUDP)\n'),
        ('\t\tif minDelay == 0 || minDelay > history.Delay+g.tolerance {\n',
         '\t\tif minOutbound == nil || uint32(minDelay) > uint32(history.Delay)+uint32(g.tolerance) {\n'),
    ])
    replace_once(module / 'protocol/group/autoselector.go', [
        ('\t} else {\n\t\ts.tolerance = defaultAutoTolerance * time.Millisecond\n',
         '\t} else if s.strategy == StrategyPriority || s.balance {\n\t\ts.tolerance = defaultAutoTolerance * time.Millisecond\n'),
        ('''\tvalue time.Duration
	err   error
	at    time.Time
}

func (s *AutoSelector) runRound''',
         '''	value time.Duration
	err   error
	at    time.Time
	recorded bool
}

func (s *AutoSelector) runRound'''),
        ('''\t\t\tvalue, err := s.probe(detour)
			s.access.Lock()
			s.probesInFlight--
			s.access.Unlock()

			mu.Lock()
			results = append(results, probeResult{tag: tag, value: value, err: err, at: time.Now()})''',
         '''			value, err := s.probe(detour)
			result := probeResult{tag: tag, value: value, err: err, at: time.Now()}
			s.access.Lock()
			s.probesInFlight--
			if health := s.members[tag]; health != nil && err == nil && value != rttFailed &&
				s.strategy != StrategyPriority && !s.balance && s.tolerance == 0 {
				// Successful probes don't need the failure/outage decision at the end of the round.
				health.put(value, result.at)
				health.lastDialErr = ""
				health.clearCooldown()
				s.evaluateLocked(result.at)
				result.recorded = true
			}
			s.access.Unlock()

			mu.Lock()
			results = append(results, result)'''),
        ('''\tfor _, result := range results {
		health, loaded := s.members[result.tag]''',
         '''	for _, result := range results {
		if result.recorded {
			continue
		}
		health, loaded := s.members[result.tag]'''),
        ('''\t\tstats := health.stats(now)
		node := &rankedNode{tag: tag, stats: stats}''',
         '''		stats := health.stats(now)
		if !byPriority && !s.balance && s.tolerance == 0 && stats.Alive() {
			// Rank by the latest live RTT, with the full history still deciding health.
			for _, sample := range health.samples {
				if sample.value > 0 && sample.at.Equal(health.lastOK) {
					stats.Average = sample.value
					break
				}
			}
		}
		node := &rankedNode{tag: tag, stats: stats}'''),
        ('''\tif len(candidates) == 0 {
		// Nothing qualified for this network.''',
         '''	if len(candidates) == 0 && s.strategy != StrategyPriority && !s.balance {
		// A recently successful path still beats an untested fallback, even
		// if the stricter passive/qualification gates would keep it out.
		for _, node := range s.ranked {
			if node.tier != tierHealthy {
				continue
			}
			if detour, loaded := s.outbounds[node.tag]; loaded && common.Contains(detour.Network(), network) {
				candidates = append(candidates, node)
			}
		}
	}
	if len(candidates) == 0 {
		// Nothing qualified for this network.'''),
    ])


def copytree_writable(source: Path, copy: Path):
    if copy.exists():
        shutil.rmtree(copy, onerror=lambda f, p, _: (os.chmod(p, stat.S_IWRITE), f(p)))
    shutil.copytree(source, copy)
    for root, dirs, files in os.walk(copy):
        for name in dirs + files:
            os.chmod(os.path.join(root, name), stat.S_IREAD | stat.S_IWRITE | (stat.S_IEXEC if name in dirs else 0))


def apply_overlay(copy: Path, work: Path):
    client = copy / 'common/tls/reality_client.go'
    text = client.read_text(encoding='utf-8')
    assert text.count(FILTER) == 1, 'sing-box REALITY client changed; review script/reality_overlay.py'
    text = text.replace(FILTER, '')
    if 'common.' not in text:
        text = text.replace('\t"github.com/sagernet/sing/common"\n', '')
    client.write_text(text, encoding='utf-8', newline='\n')
    # A WireGuard endpoint behind a detour (a chain hop, WARP over a proxy) does not use the default network: rebinding
    # it there dropped the flow to the next hop, and the tunnel stalled until the 15 s handshake retry.
    endpoint = copy / 'protocol/wireguard/endpoint.go'
    text = endpoint.read_text(encoding='utf-8')
    for old, new in [
        ('\tonDemand       bool\n', '\tonDemand       bool\n\tdetoured       bool\n'),
        ('\t\tonDemand:       options.OnDemand,\n', '\t\tonDemand:       options.OnDemand,\n\t\tdetoured:       options.Detour != "",\n'),
        ('func (w *Endpoint) InterfaceUpdated(ctx context.Context) {\n\tif !w.started.Load() {',
         'func (w *Endpoint) InterfaceUpdated(ctx context.Context) {\n\tif !w.started.Load() || w.detoured {'),
    ]:
        assert text.count(old) == 1, 'sing-box WireGuard endpoint changed; review script/reality_overlay.py'
        text = text.replace(old, new)
    endpoint.write_text(text, encoding='utf-8', newline='\n')
    patch = Path("sing-box-urltest.patch").resolve()
    subprocess.run(
        ["git", "apply", "--whitespace=error", str(patch)],
        cwd=copy,
        env={**os.environ, "GIT_CEILING_DIRECTORIES": str(work)},
        check=True,
    )
    patch_auto_selection(copy)
    replace_once(copy / 'protocol/tun/inbound.go', [
        ('ForwarderBindInterface: C.IsDarwin,',
         'ForwarderBindInterface: C.IsDarwin || (C.IsAndroid && t.platformInterface != nil),'),
    ])


def main():
    go = os.environ.get('GOCMD', 'go')
    work = Path('.rawline').resolve()
    work.mkdir(exist_ok=True)
    version = re.match(r'go(\d+)\.(\d+)', subprocess.check_output([go, 'env', 'GOVERSION'], text=True).strip())
    assert version and (int(version[1]), int(version[2])) >= (1, 27), 'the Android build needs Go 1.27'
    # The Android build: go.mod replaces sing-box with the vendored fork under core/third_party.
    # gomobile builds outside the module and refuses -modfile, so go.mod is edited in place.
    assert sys.argv[1:] == ['--in-place'], 'run from core/ with --in-place'
    source = Path('third_party/sing-box').resolve()
    assert (source / 'go.mod').is_file(), 'vendored sing-box is missing'
    copy = work / 'sing-box'
    copytree_writable(source, copy)
    apply_overlay(copy, work)
    subprocess.check_call([go, 'mod', 'edit', f'-replace={MODULE}=./.rawline/sing-box'])


if __name__ == '__main__':
    main()
