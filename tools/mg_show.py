# -*- coding: utf-8 -*-
"""打印 microG dex dump 的指定行区间。"""
import io
import sys

path = sys.argv[1]
start = int(sys.argv[2])
count = int(sys.argv[3]) if len(sys.argv) > 3 else 60
lines = io.open(path, encoding="utf-8", errors="replace").read().splitlines()
for line in lines[start:start + count]:
    print(line.rstrip()[:180])
