#!/usr/bin/env python3
"""Copy the vendored route profiles into the APK assets.

The profiles and the rule-set catalogue live in vendor/routeprofiles (the fork's own copy);
the app reads them from assets/routeprofiles, which is generated and not committed.
"""
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "vendor" / "routeprofiles"
DEST = ROOT / "app" / "src" / "main" / "assets" / "routeprofiles"


def main():
    if DEST.exists():
        shutil.rmtree(DEST)
    (DEST / "profile").mkdir(parents=True)
    shutil.copyfile(SOURCE / "srslist.h", DEST / "srslist.h")
    for profile in sorted((SOURCE / "profile").iterdir()):
        if profile.is_file():
            shutil.copyfile(profile, DEST / "profile" / profile.name)
    print("staged", len(list((DEST / "profile").iterdir())), "profiles and srslist.h")


if __name__ == "__main__":
    main()
