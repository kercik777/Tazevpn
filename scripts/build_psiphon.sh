#!/usr/bin/env bash
# Builds the Psiphon tunnel (CluvexStudio/psiphon-tunnel-core ConsoleClient) as libpsiphon.so per Android ABI.
#
# The binary is named like a shared library on purpose: Android packages anything under jniLibs and extracts it into
# the app's nativeLibraryDir on install, which is the one place an app is allowed to exec from. The app starts it with
# a JSON config and reads its notices from stderr (see PsiphonTunnel.kt).
#
# The build is optional: without the artifact the app simply hides the Psiphon row (PsiphonTunnel.available()).
set -euo pipefail

revision=83aa73b9b982e7421e00117f5b0c5aceb5dda452
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
out_root="${PSIPHON_OUT:-$root/deployment/psiphon}"
abis="${PSIPHON_ABIS:-arm64-v8a}"

ndk="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "$ndk" ] || [ ! -d "$ndk" ]; then
  echo "::warning::ANDROID_NDK_HOME is not set; skipping the Psiphon tunnel"
  exit 0
fi
toolchain="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"

if ! command -v go >/dev/null 2>&1; then
  echo "::warning::go is not installed; skipping the Psiphon tunnel"
  exit 0
fi

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

git init --quiet "$work/psiphon"
git -C "$work/psiphon" fetch --quiet --depth 1 https://github.com/CluvexStudio/psiphon-tunnel-core.git "$revision"
git -C "$work/psiphon" checkout --quiet FETCH_HEAD

# Go 1.27 added LocalCertificate [][]byte to crypto/tls.ConnectionState; the vendored psiphon-tls asserts an exact
# struct match in init() and panics at startup without it.
if go version | grep -Eq 'go\.(2[7-9]|[3-9][0-9])'; then
  python3 - "$work/psiphon/vendor/github.com/Psiphon-Labs/psiphon-tls/common.go" <<'PY'
import sys
from pathlib import Path
p = Path(sys.argv[1])
text = p.read_text(encoding="utf-8")
if "LocalCertificate [][]byte" not in text:
    anchor = "\tHelloRetryRequest bool\n\n\t// ekm is a closure exposed via ExportKeyingMaterial.\n"
    assert text.count(anchor) == 1, "psiphon-tls ConnectionState anchor changed"
    p.write_text(
        text.replace(anchor, "\tHelloRetryRequest bool\n\n\tLocalCertificate [][]byte\n\n\t// ekm is a closure exposed via ExportKeyingMaterial.\n", 1),
        encoding="utf-8",
        newline="\n",
    )
PY
fi

abi_arch() {
  case "$1" in
    arm64-v8a) echo "arm64|" ;;
    armeabi-v7a) echo "arm|7" ;;
    x86_64) echo "amd64|" ;;
    x86) echo "386|" ;;
    *) echo "" ;;
  esac
}

abi_cc() {
  case "$1" in
    arm64-v8a) echo "$toolchain/aarch64-linux-android21-clang" ;;
    armeabi-v7a) echo "$toolchain/armv7a-linux-androideabi21-clang" ;;
    x86_64) echo "$toolchain/x86_64-linux-android21-clang" ;;
    x86) echo "$toolchain/i686-linux-android21-clang" ;;
    *) echo "" ;;
  esac
}

for abi in $abis; do
  pair="$(abi_arch "$abi")"
  if [ -z "$pair" ]; then
    echo "::warning::unknown Psiphon ABI: $abi"
    continue
  fi
  goarch="${pair%%|*}"
  goarm="${pair##*|}"
  cc="$(abi_cc "$abi")"
  out="$out_root/$abi"
  mkdir -p "$out"
  (
    cd "$work/psiphon"
    export GOOS=android GOARCH="$goarch" GOARM="$goarm" CGO_ENABLED=1 GOFLAGS=-mod=vendor CC="$cc"
    go build -buildmode=pie -trimpath -ldflags "-s -w -checklinkname=0" -o "$out/libpsiphon.so" ./ConsoleClient
  )
  cp "$work/psiphon/LICENSE" "$out/Psiphon-LICENSE" 2>/dev/null || true
  printf '%s\n' 'Original source: https://github.com/CluvexStudio/psiphon-tunnel-core' "Revision: $revision" > "$out/SOURCES.txt"
  (cd "$out" && sha256sum libpsiphon.so > SHA256SUMS)
  ls -lh "$out/libpsiphon.so"
done
