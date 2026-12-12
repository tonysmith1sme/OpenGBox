"""Dump the current screen via uiautomator and print text -> centre coordinates.

Usage:  python tools/uidump.py [--tap TEXT] [--xml .verify/ui.xml]
"""
import io
import re
import subprocess
import sys

TAG = re.compile(r'text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
DESC = re.compile(
    r'content-desc="([^"]+)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'
)


def main() -> int:
    target = None
    xml_path = ".verify/ui.xml"
    args = sys.argv[1:]
    i = 0
    while i < len(args):
        if args[i] == "--tap":
            target = args[i + 1]
            i += 2
        elif args[i] == "--xml":
            xml_path = args[i + 1]
            i += 2
        else:
            i += 1

    subprocess.run(
        ["adb", "shell", "uiautomator", "dump", "/sdcard/ui.xml"],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        check=False,
    )
    subprocess.run(
        ["adb", "pull", "/sdcard/ui.xml", xml_path],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        check=False,
    )
    xml = io.open(xml_path, encoding="utf-8", errors="replace").read()
    rows = []
    for m in TAG.finditer(xml):
        text = m.group(1).strip()
        if not text:
            continue
        x0, y0, x1, y1 = (int(m.group(k)) for k in range(2, 6))
        rows.append((text, (x0 + x1) // 2, (y0 + y1) // 2, x0, y0, x1, y1))

    for text, cx, cy, x0, y0, x1, y1 in rows:
        print("%-46s %5d,%5d   [%d,%d][%d,%d]" % (text, cx, cy, x0, y0, x1, y1))

    # 图标类节点没有 text，靠 content-desc 定位（例如每行的“重新登录/退出登录”）
    for m in DESC.finditer(xml):
        desc = m.group(1).strip()
        if not desc:
            continue
        x0, y0, x1, y1 = (int(m.group(k)) for k in range(2, 6))
        print("#%-45s %5d,%5d   [%d,%d][%d,%d]" % (desc, (x0 + x1) // 2, (y0 + y1) // 2, x0, y0, x1, y1))
        rows.append((desc, (x0 + x1) // 2, (y0 + y1) // 2, x0, y0, x1, y1))

    if target:
        hit = [r for r in rows if r[0] == target] or [r for r in rows if target in r[0]]
        if not hit:
            print("!! no node matching %r" % target)
            return 2
        text, cx, cy, *_ = hit[0]
        print("tap %r -> %d,%d" % (text, cx, cy))
        subprocess.run(["adb", "shell", "input", "tap", str(cx), str(cy)], check=False)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
