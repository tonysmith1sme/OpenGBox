# -*- coding: utf-8 -*-
"""找某个接口/类的实现者：扫描 dexdump 里 `Interfaces -` 段与 `Superclass` 段。

用法: python tools/find_impl.py <descriptor> [dump 文件...]
"""
import glob
import io
import sys

desc = sys.argv[1].strip()
files = sys.argv[2:] or (sorted(glob.glob(".analysis/psdex/c*.txt")))

for f in files:
    lines = io.open(f, encoding="utf-8", errors="replace").read().splitlines()
    cur = None
    in_ifaces = False
    for i, line in enumerate(lines):
        s = line.strip()
        if s.startswith("Class descriptor  :"):
            cur = s.split("'")[1] if "'" in s else None
            in_ifaces = False
            continue
        if s.startswith("Interfaces"):
            in_ifaces = "-" not in s
            continue
        if in_ifaces:
            if s.startswith("#") and desc in s:
                print("%s %s" % (f.split("/")[-1].split("\\")[-1], cur))
            in_ifaces = in_ifaces and (s.startswith("#") or s.startswith("Class descriptor"))
