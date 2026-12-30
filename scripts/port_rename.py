#!/usr/bin/env python3
"""One-off port step: rename the app package and the original brand tokens.

Run from the repository root.  It rewrites text files in place and moves the
directories whose names carry the old package.
"""
import os
import re
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OLD_PKG = "tkm.vitamin.vpn"
NEW_PKG = "tkm.vitamin.vpn"
OLD_PATH = "tkm/vitamin/vpn"
NEW_PATH = "tkm/vitamin/vpn"

TEXT_SUFFIXES = {
    ".kt", ".java", ".aidl", ".xml", ".kts", ".pro", ".txt", ".json", ".md", ".yml", ".yaml",
    ".properties", ".py", ".sh", ".hpp", ".cpp", ".gradle", ".html", ".js", ".css", ".srt", ".h",
}
SKIP_DIRS = {".git", "graphify-out", "rawline-core", "vendor", "build", ".gradle", ".idea"}

# Resource identifiers that carried the old brand (kept unique where both spellings existed).
RESOURCE_RENAMES = {
    "profiles_copy_vitamin_links": "profiles_copy_vitamin_links",
    "profiles_copy_vitamin_links_legacy": "profiles_copy_vitamin_links_legacy",
    "vitamin_link": "vitamin_link",
    "vitamin_link_legacy": "vitamin_link_legacy",
    "support_vitamin": "support_vitamin",
    "action_selection_copy_vitamin": "action_selection_copy_vitamin",
    "action_selection_qr_vitamin": "action_selection_qr_vitamin",
    "vitamin_grey_secondary": "vitamin_grey_secondary",
    "ic_vpn_tile": "ic_vpn_tile",
}


def is_text(path: Path) -> bool:
    return path.suffix.lower() in TEXT_SUFFIXES or path.name in {"LICENSE", "AUTHORS", "NOTICE"}


def brand_replacements(text: str, path: Path) -> str:
    # Package names (Kotlin, Java, AIDL, manifest, Gradle, ProGuard, paths).
    text = text.replace(OLD_PATH, NEW_PATH)
    text = text.replace(OLD_PKG, NEW_PKG)
    # Resource identifiers.
    for old, new in RESOURCE_RENAMES.items():
        text = re.sub(r"(?<![A-Za-z0-9_])" + re.escape(old) + r"(?![A-Za-z0-9_])", new, text)
    return text


def strings_replacements(text: str) -> str:
    # Deep-link schemes shown in hints: the parsers keep accepting the old ones.
    text = text.replace("rawline://", "vitamin://").replace("throne://", "vitamin://")
    text = text.replace("Rawline Desktop", "desktop")
    text = re.sub(r"Rawline\s*桌面版", "桌面版", text)
    text = text.replace("ThroneForAndroid", "Vitamin Vpn")
    text = text.replace("Rawline", "Vitamin Vpn").replace("Throne", "Vitamin Vpn")
    text = text.replace("RAWLINE", "Vitamin Vpn").replace("THRONE", "Vitamin Vpn")
    text = text.replace("rawline", "Vitamin Vpn").replace("throne", "Vitamin Vpn")
    # "a Rawline or Throne link" style duplicates.
    text = re.sub(r"Vitamin Vpn(\s+\S+\s+)Vitamin Vpn", r"Vitamin Vpn", text)
    return text


def main() -> int:
    changed = 0
    for dirpath, dirnames, filenames in os.walk(ROOT):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
        for name in filenames:
            path = Path(dirpath) / name
            if not is_text(path):
                continue
            try:
                original = path.read_text(encoding="utf-8")
            except (UnicodeDecodeError, OSError):
                continue
            text = brand_replacements(original, path)
            if path.suffix == ".xml" and "strings" in path.name:
                text = strings_replacements(text)
            if text != original:
                path.write_text(text, encoding="utf-8")
                changed += 1
    # Directories that must follow the package.
    moves = [
        (ROOT / "app/src/main/aidl/tkm/vitamin/vpn", ROOT / "app/src/main/aidl/tkm/vitamin/vpn"),
        (ROOT / "app/src/androidTest/java/tkm/vitamin/vpn", ROOT / "app/src/androidTest/java/tkm/vitamin/vpn"),
        (ROOT / "app/schemas/tkm.vitamin.vpn.database.SagerDatabase", ROOT / "app/schemas/tkm.vitamin.vpn.database.SagerDatabase"),
        (ROOT / "app/src/main/res/drawable/ic_vpn_tile.xml", ROOT / "app/src/main/res/drawable/ic_vpn_tile.xml"),
    ]
    for source, destination in moves:
        if source.exists():
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.move(str(source), str(destination))
            print("moved", source.relative_to(ROOT), "->", destination.relative_to(ROOT))
    for empty in [
        ROOT / "app/src/main/aidl/app/rawline",
        ROOT / "app/src/main/aidl/app",
        ROOT / "app/src/androidTest/java/app/rawline",
        ROOT / "app/src/androidTest/java/app",
    ]:
        while empty.exists() and not any(empty.iterdir()):
            empty.rmdir()
            empty = empty.parent
    print("rewritten files:", changed)
    return 0


if __name__ == "__main__":
    sys.exit(main())
