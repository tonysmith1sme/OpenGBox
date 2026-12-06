# -*- coding: utf-8 -*-
"""打印某个类描述符在哪个 dump 文件、哪一行，并可选导出整段。"""
import glob
import io
import sys

desc = sys.argv[1]
want = "Class descriptor  : '%s'" % desc
for f in sorted(glob.glob(".analysis/psdex/c*.txt")) + sorted(glob.glob(".analysis/mgdex/*.txt")):
    lines = io.open(f, encoding="utf-8", errors="replace").read().splitlines()
    for i, line in enumerate(lines):
        if line.strip() == want.strip():
            print(f, i)
