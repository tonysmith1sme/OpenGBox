# -*- coding: utf-8 -*-
"""沿 Superclass 往上走，打印每一层的接口。"""
import glob
import io
import sys

target = sys.argv[1]
sup = {}
ifc = {}
for f in sorted(glob.glob(".analysis/psdex/c*.txt")):
    lines = io.open(f, encoding="utf-8", errors="replace").read().splitlines()
    cur = None
    mode = 0
    for line in lines:
        s = line.strip()
        if s.startswith("Class descriptor  :"):
            cur = s.split("'")[1]
            ifc.setdefault(cur, [])
            mode = 0
            continue
        if s.startswith("Superclass        :"):
            if "'" in s:
                sup[cur] = s.split("'")[1]
            continue
        if s.startswith("Interfaces"):
            mode = 1
            continue
        if mode == 1:
            if s.startswith("Static fields"):
                mode = 0
                continue
            if "'" in s:
                ifc.setdefault(cur, []).append(s.split("'")[1])

d = target
depth = 0
while d and depth < 15:
    print("%s%s  ifaces=%s" % ("  " * depth, d, ifc.get(d, [])))
    d = sup.get(d)
    depth += 1
