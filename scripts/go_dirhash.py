"""Go module directory hashes (`h1:`), as `go mod download` reports them.

The vendored core forks under rawline-core/core/third_party are checked against the
checksums of the modules the upstream core build pinned, without a Go toolchain.
"""
import base64
import hashlib
import os
from pathlib import Path


def _hash1(entries) -> str:
    """entries: iterable of (name, bytes)."""
    digest = hashlib.sha256()
    for name, data in sorted(entries, key=lambda item: item[0]):
        if "\n" in name:
            raise ValueError("filenames with newlines are not supported")
        digest.update(("%s  %s\n" % (hashlib.sha256(data).hexdigest(), name)).encode())
    return "h1:" + base64.b64encode(digest.digest()).decode()


def _walk(root: Path):
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = sorted(d for d in dirnames if d != ".git")
        for name in sorted(filenames):
            path = Path(dirpath) / name
            if path.is_symlink() or not path.is_file():
                continue
            yield path.relative_to(root).as_posix(), path


def hash_dir(directory, prefix: str) -> str:
    """dirhash.HashDir(directory, prefix, Hash1)."""
    root = Path(directory)
    return _hash1((f"{prefix}/{rel}", path.read_bytes()) for rel, path in _walk(root))


def hash_file(path, name: str = "go.mod") -> str:
    """The go.mod checksum (`/go.mod` lines of go.sum)."""
    return _hash1([(name, Path(path).read_bytes())])
