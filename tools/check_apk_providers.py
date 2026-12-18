"""Reject host APKs that claim another application's ContentProvider authorities."""

import argparse
from collections import Counter
from pathlib import Path
import re
import subprocess
import sys


def check_manifest(tree: str) -> int:
    # aapt2 also lists <queries><provider> entries. Only providers belonging
    # directly to <application> reserve a name at package installation time.
    stack = []
    package = None
    authorities = []
    providers = 0
    for line in tree.splitlines():
        element = re.match(r"^(\s*)E: ([^ ]+)", line)
        if element:
            depth = len(element[1])
            while stack and stack[-1][0] >= depth:
                stack.pop()
            if element[2] == "provider" and stack and stack[-1][1] == "application":
                providers += 1
            stack.append((depth, element[2]))
            continue
        if not stack:
            continue
        if stack[-1][1] == "manifest":
            match = re.match(r'^\s*A: package="([^"]+)"', line)
            if match:
                package = match[1]
        elif len(stack) > 1 and stack[-2][1] == "application" and stack[-1][1] == "provider":
            match = re.match(r'^\s*A: (?:.*:)?authorities(?:\([^)]+\))?="([^"]*)"', line)
            if match:
                authorities.append(match[1])

    if not package or not providers or len(authorities) != providers:
        raise ValueError(f"cannot verify manifest: package={package}, providers={providers}, "
                         f"authority attributes={len(authorities)}")
    names = Counter(name.strip() for aliases in authorities for name in aliases.split(";"))
    foreign = sorted(name for name in names if not name.startswith(package + "."))
    duplicates = sorted(name for name, count in names.items() if count > 1)
    missing = sorted(f"{package}.{suffix}" for suffix in ("updates", "guestalarms", "guestchanges")
                     if f"{package}.{suffix}" not in names)
    if foreign or duplicates or missing:
        raise ValueError(f"foreign={foreign}, duplicate={duplicates}, missing={missing}")
    return len(names)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--aapt2", default="aapt2")
    parser.add_argument("apks", type=Path, nargs="+")
    args = parser.parse_args()
    failed = False
    for apk in args.apks:
        try:
            tree = subprocess.check_output(
                [args.aapt2, "dump", "xmltree", str(apk), "--file", "AndroidManifest.xml"],
                encoding="utf-8", errors="replace",
            )
            count = check_manifest(tree)
            print(f"{apk.name}: {count} provider authorities in the host namespace")
        except (OSError, subprocess.CalledProcessError, ValueError) as exc:
            print(f"{apk.name}: {exc}", file=sys.stderr)
            failed = True
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())
