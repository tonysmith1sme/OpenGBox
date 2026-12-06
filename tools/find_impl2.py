# -*- coding: utf-8 -*-
"""找实现某接口的类（修正版：`Interfaces        -` 表示没有接口）。"""
import glob
import io
import sys

desc = sys.argv[1].strip()
files = sys.argv[2:] or sorted(glob.glob(".analysis/psdex/c*.txt"))

for f in files:
    lines = io.open(f, encoding="utf-8", errors="replace").read().splitlines()
    cur = None
    in_if = False
    for line in lines:
        s = line.strip()
        if s.startswith("Class descriptor  :"):
            cur = s.split("'")[1] if "'" in s else None
            in_if = False
            continue
        if s.startswith("Interfaces"):
            in_if = not s.endswith("-")
            continue
        if in_if:
            if desc in s:
                print("%s %s" % (f.replace("\\", "/").split("/")[-1], cur))
            if s.startswith("Static fields") or s.startswith("Instance fields"):
                in_if = False
