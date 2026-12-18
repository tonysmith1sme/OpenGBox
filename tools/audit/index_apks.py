"""Reproduce a component inventory from the local GBox APK and its exact embedded APKs."""
import argparse
import collections
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import zipfile

BASE = Path("GBox_1.8.4.02.apk")
EXPECTED = "e19f71b249ae190067c52de84c586696315b8e305192c56710961fa72334f5ad"
OUT = Path("docs/gbox-audit")
KINDS = ("activity", "activity-alias", "service", "receiver", "provider")


def sha(handle):
    h = hashlib.sha256()
    for block in iter(lambda: handle.read(1024 * 1024), b""):
        h.update(block)
    return h.hexdigest()


def manifest(tool, path):
    text = subprocess.check_output([str(tool), "dump", "xmltree", str(path), "--file",
                                    "AndroidManifest.xml"]).decode("utf8", errors="replace")
    elements = []
    stack = []
    for line in text.splitlines():
        element = re.match(r"^(\s*)E: ([^ ]+) ", line)
        if element:
            indent = len(element[1])
            while stack and stack[-1][0] >= indent:
                stack.pop()
            entry = {"tag": element[2], "attrs": {}, "actions": []}
            if stack:
                entry["parent"] = stack[-1][1]["tag"]
            if element[2] == "action":
                owner = next((v for _, v in reversed(stack) if v["tag"] in KINDS), None)
                if owner:
                    owner["actions"].append(entry["attrs"])
            stack.append((indent, entry))
            elements.append(entry)
            continue
        attr = re.match(r'^\s*A: (?:http://schemas.android.com/apk/res/android:)?([\w-]+)(?:\([^)]*\))?=(?:"([^"]*)"|(\S+))', line)
        if attr and stack:
            stack[-1][1]["attrs"][attr[1]] = attr[2] if attr[2] is not None else attr[3]
    root = next(e["attrs"] for e in elements if e["tag"] == "manifest")
    pkg = root["package"]
    components = [e for e in elements if e["tag"] in KINDS and e.get("parent") == "application"]
    queries = [e["attrs"]["name"] for e in elements if e["tag"] == "package"
               and e.get("parent") == "queries" and "name" in e["attrs"]]
    process = collections.Counter()
    routes = []
    for e in components:
        attrs = e["attrs"]
        proc = attrs.get("process", "default")
        process[re.sub(r"\d+$", "#", proc)] += 1
        for action in e["actions"]:
            name = action.get("name", "")
            if (".downloadservice.intent.action." in name or
                    name in ("android.intent.action.PACKAGE_ADDED", "android.intent.action.PACKAGE_REPLACED",
                             "android.intent.action.LOCALE_CHANGED", "android.intent.action.MY_PACKAGE_REPLACED")):
                routes.append([name, e["tag"], attrs.get("name"), proc, attrs.get("exported", "implicit")])
    return {"package": pkg, "version": root.get("versionName"), "versionCode": root.get("versionCode"),
            "components": dict(sorted(collections.Counter(e["tag"] for e in components).items())),
            "componentProcesses": dict(sorted(process.items())), "queriedPackages": sorted(set(queries)),
            "selectedRoutes": sorted(routes)}


def scan(tool, path, source, expected):
    with path.open("rb") as handle:
        actual = sha(handle)
    if actual != expected:
        raise ValueError(f"Different APK revision or nested APK: {source}")
    result = {"entry": source, "sha256": actual, **manifest(tool, path)}
    with zipfile.ZipFile(path) as archive:
        files = [entry for entry in archive.infolist() if not entry.is_dir()]
        dex = []
        libs = collections.defaultdict(list)
        for entry in files:
            name = entry.filename
            if re.fullmatch(r"classes\d*\.dex", name):
                with archive.open(entry) as stream:
                    header = stream.read(112)
                if not header.startswith(b"dex\n"):
                    raise ValueError(f"Unsupported DEX format: {source} {name}")
                dex.append({"name": name, "classDefs": struct.unpack_from("<I", header, 96)[0]})
            if name.endswith(".so"):
                libs[name.rsplit("/", 1)[0]].append(name.split("/")[-1])
        result["dex"] = sorted(dex, key=lambda d: d["name"])
        result["native"] = {k: sorted(v) for k, v in sorted(libs.items())}
        result["files"] = len(files)
        result["resources"] = sum(e.filename.startswith("res/") for e in files)
        result["assets"] = sum(e.filename.startswith("assets/") for e in files)
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--aapt2", type=Path)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    tool = args.aapt2
    if not tool:
        sdk = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
        if not sdk:
            raw = Path("OpenGBox-app/local.properties").read_text(encoding="utf8")
            sdk = next(line.split("=", 1)[1].strip().replace("\\:", ":").replace("\\\\", "\\")
                       for line in raw.splitlines() if line.startswith("sdk.dir="))
        tool = Path(sdk) / "build-tools" / "36.0.0" / ("aapt2.exe" if os.name == "nt" else "aapt2")
    rows = [scan(tool, BASE, BASE.name, EXPECTED)]
    with zipfile.ZipFile(BASE) as archive:
        for name in sorted(e for e in archive.namelist() if e.endswith(".apk")):
            if not re.fullmatch(r"assets/preset_apps/[\w.-]+\.apk", name):
                raise ValueError(name)
            with archive.open(name) as nested:
                digest = sha(nested)
            rows.append(scan(tool, Path(".analysis/apktool") / name, name, digest))
    dst = OUT / "apk-components.json"
    rendered = json.dumps(rows, indent=2, ensure_ascii=False) + "\n"
    if args.check:
        if dst.read_text(encoding="utf8") != rendered:
            raise ValueError(f"{dst} is stale")
    else:
        dst.write_text(rendered, encoding="utf8", newline="\n")
    for row in rows:
        print(row["package"], len(row["dex"]), sum(d["classDefs"] for d in row["dex"]),
              sum(row["components"].values()), len(row["selectedRoutes"]))


if __name__ == "__main__":
    main()
