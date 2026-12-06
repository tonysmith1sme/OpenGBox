# -*- coding: utf-8 -*-
"""打印接口继承链：给定接口，沿 Interfaces 往上找，直到没有。"""
import glob
import io
import sys

target = sys.argv[1]
paths = []
for f in sorted(glob.glob(".analysis/psdex/c*.txt")):
    paths.append(f)

iface = {}   # desc -> list of super interfaces
superc = {}
for f in paths:
    lines = io.open(f, encoding="utf-8", errors="replace").read().splitlines()
    cur = None
    mode = 0
    for line in lines:
        s = line.strip()
        if s.startswith("Class descriptor  :"):
            cur = s.split("'")[1]
            iface.setdefault(cur, [])
            mode = 0
            continue
        if s.startswith("Interfaces"):
            mode = 1
            continue
        if mode == 1:
            if s.startswith("Static fields"):
                mode = 0
                continue
            if "'" in s:
                iface.setdefault(cur, []).append(s.split("'")[1])

seen = set()
stack = [target]
while stack:
    d = stack.pop()
    if d in seen:
        continue
    seen.add(d)
    print(d, "->", iface.get(d, []))
    stack.extend(iface.get(d, []))
