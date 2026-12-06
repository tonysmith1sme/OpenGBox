# -*- coding: utf-8 -*-
"""列出所有实现了 `Lbal*` 家族接口的类，以及 Application 相关类。"""
import glob
import io

files = sorted(glob.glob(".analysis/psdex/c*.txt"))
for f in files:
    lines = io.open(f, encoding="utf-8", errors="replace").read().splitlines()
    cur = None
    mode = 0
    superc = None
    for line in lines:
        s = line.strip()
        if s.startswith("Class descriptor  :"):
            cur = s.split("'")[1]
            mode = 0
            superc = None
            continue
        if s.startswith("Superclass        :"):
            superc = s.split("'")[1] if "'" in s else None
            continue
        if s.startswith("Interfaces"):
            mode = 1
            continue
        if mode == 1:
            if s.startswith("Static fields"):
                mode = 0
                continue
            if "'Lbal" in s:
                print("%s %s extends %s  %s" % (f.replace("\\", "/").split("/")[-1], cur, superc, s[:60]))
