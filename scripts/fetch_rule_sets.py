#!/usr/bin/env python3
"""Download the route presets' rule-sets into the APK assets.

The presets name a few hundred sets; shipping all of them would add megabytes to
every APK, so only the ones the vendored presets actually use are fetched
(`assets/rule-sets/<tag>.srs`). The app unpacks them once per install
(BundledRuleSets) and names them as a rule-set's `initial_path`, so the first
start needs no download; a set that is missing here is simply fetched at runtime
as before.

URLs come from vendor/routeprofiles/srslist.h, the same catalogue the app
downloads from.
"""
import argparse
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CATALOGUE = ROOT / "vendor" / "routeprofiles" / "srslist.h"
PROFILES = ROOT / "vendor" / "routeprofiles" / "profile"
DEST = ROOT / "app" / "src" / "main" / "assets" / "rule-sets"

# Always shipped: the sets every stock preset uses, whatever the vendored profiles hold.
BASELINE = [
    "geoip-cn",
    "geoip-ru",
    "geosite-cn",
    "geosite-ru",
    "geosite-category-ads-all",
    "geosite-category-ads",
    "geosite-category-ai-!cn",
    "geosite-category-games-!cn",
    "geosite-category-media-!cn",
    "geosite-category-pt-!cn",
]

# The sets a redirect to Cloudflare's ranges keeps the first thought off the table, but they are large.
MAX_BYTES = 4 * 1024 * 1024

ENTRY = re.compile(r'\{"([^"]+)",\s*"([^"]+)"\}')


def catalogue() -> dict:
    text = CATALOGUE.read_text(encoding="utf-8")
    return {tag: url for tag, url in ENTRY.findall(text)}


def preset_tags() -> list:
    """Rule-set tags the vendored presets name."""
    tags = set()
    if PROFILES.is_dir():
        for path in sorted(PROFILES.iterdir()):
            if not path.is_file():
                continue
            try:
                text = path.read_text(encoding="utf-8")
            except (OSError, UnicodeDecodeError):
                continue
            for match in re.finditer(r'"rule_set"\s*:\s*(\[[^\]]*\]|"[^"]*")', text):
                tags.update(re.findall(r'"([^"]+)"', match.group(1)))
    return sorted(tags)


def download(url: str, path: Path) -> None:
    request = urllib.request.Request(url, headers={"User-Agent": "rawline-build"})
    with urllib.request.urlopen(request, timeout=60) as response:
        data = response.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise ValueError("larger than %d bytes" % MAX_BYTES)
    if not data:
        raise ValueError("empty file")
    path.write_bytes(data)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--tags", help="comma-separated tags, or 'all'")
    parser.add_argument("--keep", action="store_true", help="keep the sets already downloaded")
    args = parser.parse_args()

    known = catalogue()
    if args.tags == "all":
        wanted = sorted(known)
    elif args.tags:
        wanted = [tag.strip() for tag in args.tags.split(",") if tag.strip()]
    else:
        wanted = sorted({tag for tag in BASELINE + preset_tags() if tag in known})
    if not wanted:
        print("no rule-sets to fetch")
        return 0

    DEST.mkdir(parents=True, exist_ok=True)
    if not args.keep:
        for stale in DEST.glob("*.srs"):
            stale.unlink()

    fetched = 0
    for tag in wanted:
        url = known.get(tag)
        if not url:
            print("skip %s: not in the catalogue" % tag)
            continue
        path = DEST / (tag + ".srs")
        try:
            download(url, path)
        except (urllib.error.URLError, OSError, ValueError) as error:
            print("skip %s: %s" % (tag, error))
            path.unlink(missing_ok=True)
            continue
        fetched += 1
        print("%s (%d bytes)" % (tag, path.stat().st_size))
    print("fetched %d of %d rule-sets" % (fetched, len(wanted)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
