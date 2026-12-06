"""Download the pinned native assets and check them against the lock files.

Used by `.github/workflows/mirror-assets.yml` to copy the assets from the upstream releases into ours: the build
must not stop working if the upstream repository disappears. Nothing is rewritten here — the files keep the exact
bytes the lock files already pin, so switching the lock `url` fields later changes no checksum.
"""
import hashlib
import json
import sys
import urllib.request
from pathlib import Path

root = Path(__file__).resolve().parent.parent


def pinned():
    """Every {url, sha256} pair the lock files pin, in file order."""
    found, seen = [], set()

    def walk(node):
        if isinstance(node, dict):
            url, digest = node.get('url'), node.get('sha256')
            if isinstance(url, str) and isinstance(digest, str) and (url, digest) not in seen:
                seen.add((url, digest))
                found.append((url, digest))
            for value in node.values():
                walk(value)
        elif isinstance(node, list):
            for value in node:
                walk(value)

    for name in ('native-transports.lock.json', 'transport-sources.lock.json'):
        walk(json.loads((root / name).read_text()))
    return found


def main():
    destination = Path(sys.argv[1] if len(sys.argv) > 1 else 'mirror')
    destination.mkdir(parents=True, exist_ok=True)
    pairs = pinned()
    if not pairs:
        raise SystemExit('no pinned assets found')
    for url, expected in pairs:
        name = url.rsplit('/', 1)[1]
        target = destination / name
        if target.exists():
            print('cached', name)
        else:
            print('fetching', url)
            with urllib.request.urlopen(url, timeout=300) as response:
                target.write_bytes(response.read())
        actual = hashlib.sha256(target.read_bytes()).hexdigest()
        assert actual == expected, f'checksum mismatch for {name}: {actual} != {expected}'
        print('verified', name, target.stat().st_size)
    print(f'{len(pairs)} assets verified in {destination}')


if __name__ == '__main__':
    main()
