# Vendored core sources

Everything under this directory is source that the core build needs and that the fork keeps
inside its own repository, so that a build never depends on the original developer's
accounts, repositories or release downloads.

| Directory | Upstream repository | Commit | Module path it replaces |
| --- | --- | --- | --- |
| `sing-box` | `github.com/throneproj/sing-box` | `9c9776a477b6946ccce4fd4f8b93943056e997ea` | `github.com/sagernet/sing-box` |
| `xray-core` | `github.com/throneproj/xray-core` | `eea0cb078b79dd179da15458962fc8efec74a17a` | `github.com/xtls/xray-core` |
| `sing` | `github.com/throneproj/sing` | `2ce66de7d09b4f4810f08bd4ac9dfb96bfa436de` | `github.com/sagernet/sing` |
| `utls` | `github.com/throneproj/utls` | `f0ae7792aa1d8b6d53f1b9dca18efa3b24437fb3` | `github.com/metacubex/utls` |
| `wireguard-go` | `github.com/throneproj/wireguard-go` | `827ce83a4eed6ea6b90933ed2cb71cbbd5186745` | `github.com/sagernet/wireguard-go` |
| `sing-trusttunnel` | `github.com/xchacha20-poly1305/sing-trusttunnel` | `v0.3.2` (as shipped in the core) | `github.com/xchacha20-poly1305/sing-trusttunnel` |

The five forks are the exact trees of the module versions the core pinned; each one hashes to
the `h1:` checksum of that version (the values `scripts/patch_mobile_socks.py` and
`scripts/patch_mobile_xray_socks.py` check before they patch a private copy). Their own
licences are kept in the directories.

`core/go.mod` replaces the modules with these directories, so `go build` reads them from here.
