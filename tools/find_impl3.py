# -*- coding: utf-8 -*-
"""找实现某接口的类（终版：在 `Interfaces` 与 `Static fields` 之间搜描述符）。"""
import glob
import io
import sys

desc = sys.argv[1].strip()
files = sys.argv[2:] or sorted(glob.glob(".analysis/psdex/c*.txt"))

for f in files:
    lines = io.open(f, encoding="utf-8", errors="replace").read().splitlines()
    cur = None
    mode = 0
    for line in lines:
        s = line.strip()
        if s.startswith("Class descriptor  :"):
            cur = s.split("'")[1] if "'" in s else None
            mode = 0
            continue
        if s.startswith("Interfaces"):
            mode = 1
            continue
        if mode == 1:
            if s.startswith("Static fields"):
                mode = 0
                continue
            if desc in s:
                print("%s %s" % (f.replace("\\", "/").split("/")[-1], cur))
