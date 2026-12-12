# -*- coding: utf-8 -*-
"""在 microG 的 dex dump 里找 AuthManager 类定义与方法签名。"""
import glob
import io

DESC = "Lorg/microg/gms/auth/AuthManager;"
for f in sorted(glob.glob(".analysis/mgdex/*.txt")):
    lines = io.open(f, encoding="utf-8", errors="replace").read().splitlines()
    for i, line in enumerate(lines):
        if line.strip() == "Class descriptor  : '%s'" % DESC:
            print("== %s line %d" % (f, i))
            # 打印类体前 200 行，找方法名/签名
            seg = lines[i:i + 200]
            name = None
            for s in seg:
                t = s.strip()
                if t.startswith("name          :"):
                    name = t.split(":", 1)[1].strip().strip("'")
                elif t.startswith("type          :") and name:
                    print("  %s %s" % (name, t.split(":", 1)[1].strip()))
                    name = None
            break
