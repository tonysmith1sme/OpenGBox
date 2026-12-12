# -*- coding: utf-8 -*-
"""找 `arij`（Play Store 的 gRPC 服务模块列表）的构造点，以及 bavp 实现的构造点。"""
import glob
import io
import sys

target = sys.argv[1] if len(sys.argv) > 1 else "new-instance"
needle = sys.argv[2] if len(sys.argv) > 2 else "arij"

for f in sorted(glob.glob(".analysis/psdex/c*.txt")):
    lines = io.open(f, encoding="utf-8", errors="replace").read().splitlines()
    cur = None
    meth = None
    for i, line in enumerate(lines):
        s = line.strip()
        if s.startswith("Class descriptor  :"):
            cur = s.split("'")[1]
            continue
        if s.startswith("name          :"):
            meth = s.split(":", 1)[1].strip().strip("'")
            continue
        if target in line and needle in line:
            print("%s %s.%s | %s" % (f.replace("\\", "/").split("/")[-1], cur, meth, s[:120]))
