# -*- coding: utf-8 -*-
"""在 Play Store dex dump 里找 `atjk.b` 的调用方（谁真的执行服务注册）。"""
import glob
import io
import re
import sys

target = sys.argv[1] if len(sys.argv) > 1 else "atjk;.b:"
cls_re = re.compile(r"Class descriptor\s*:\s*'([^']+)'")
meth_re = re.compile(r"^\s+#\d+\s+:\s+\(in (\S+)\)")
cur_cls = None
cur_meth = None
hits = []
for f in sorted(glob.glob(".analysis/psdex/c*.txt")):
    cur_cls = None
    cur_meth = None
    for line in io.open(f, encoding="utf-8", errors="replace"):
        m = cls_re.search(line)
        if m:
            cur_cls = m.group(1)
            continue
        if "name          :" in line and cur_cls:
            pass
        if target in line:
            hits.append((f.split("/")[-1], cur_cls, line.strip()[:180]))
for h in hits:
    print(h)
print("total", len(hits))
