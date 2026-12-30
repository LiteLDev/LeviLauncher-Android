#!/usr/bin/env python3
"""Check that the built APK carries a Discord library that libgxcore.so can use.

libgxcore.so declares libdiscord_partner_sdk.so as a DT_NEEDED dependency and imports
the Discord_* functions from it, so System.loadLibrary("gxcore") fails unless every one
of those symbols is present in the APK. This script checks that statically, on the
built APK, without a device.

It is what CI can verify: the emulator's ARM translation layer does not export
__emutls_get_address, so libgxcore.so cannot be dlopen'ed there at all, and an arm64
image does not boot in reasonable time on a hosted runner. The instrumented
GxCoreLoadTest covers the load itself on a real device.

Usage: python3 scripts/check_discord_stub.py [--apk PATH]
"""

from __future__ import annotations

import argparse
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_APK = ROOT / "app/build/outputs/apk/debug/app-debug.apk"
STUB = "libdiscord_partner_sdk.so"
GXCORE = "libgxcore.so"


def dyn_symbols(path: Path) -> tuple[set[str], set[str]]:
    """(undefined, defined) dynamic symbols whose name starts with Discord_."""
    out = subprocess.run(
        ["readelf", "-sW", "--dyn-syms", str(path)], capture_output=True, text=True, check=True
    ).stdout
    und: set[str] = set()
    defined: set[str] = set()
    for line in out.splitlines():
        parts = line.split()
        if len(parts) < 8 or not parts[7].startswith("Discord_"):
            continue
        (und if parts[6] == "UND" else defined).add(parts[7])
    return und, defined


def soname(path: Path) -> str | None:
    out = subprocess.run(["readelf", "-d", str(path)], capture_output=True, text=True).stdout
    for line in out.splitlines():
        if "(SONAME)" in line:
            return line.split("[", 1)[1].split("]", 1)[0]
    return None


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", default=str(DEFAULT_APK))
    args = parser.parse_args()

    apk = Path(args.apk)
    if not apk.is_file():
        raise SystemExit(f"APK not found at {apk}")

    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        libs = [n for n in names if n.startswith("lib/arm64-v8a/") and n.endswith(".so")]
        stub_entry = next((n for n in libs if n.endswith("/" + STUB)), None)
        core_entry = next((n for n in libs if n.endswith("/" + GXCORE)), None)
        if core_entry is None:
            raise SystemExit(f"{GXCORE} is not in the APK")
        if stub_entry is None:
            raise SystemExit(
                f"{STUB} is not in the APK - build with the real Discord SDK AAR or let "
                "generateDiscordStubAar run"
            )
        with tempfile.TemporaryDirectory() as tmp:
            stub_path = Path(z.extract(stub_entry, tmp))
            core_path = Path(z.extract(core_entry, tmp))
            need, _ = dyn_symbols(core_path)
            _, have = dyn_symbols(stub_path)
            name = soname(stub_path)

    unresolved = sorted(need - have)
    print(f"{GXCORE} imports {len(need)} Discord_* symbols")
    print(f"{STUB} exports {len(have)}, SONAME {name}")
    if name != STUB:
        print(f"FAIL: SONAME is {name!r}, expected {STUB!r}")
        return 1
    if unresolved:
        print(f"FAIL: {len(unresolved)} symbols unresolved, first: {unresolved[:5]}")
        return 1
    print("OK: every Discord_* import of libgxcore.so is exported by the library in the APK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
