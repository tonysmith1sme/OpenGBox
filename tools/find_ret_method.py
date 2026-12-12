# -*- coding: utf-8 -*-
"""在指定类（含其父类链）里找返回类型匹配的方法。"""
import glob
import io
import sys

desc = sys.argv[1]
ret = sys.argv[2]
seen = set()
while desc and desc not in seen:
    seen.add(desc)
    found = False
    superc = None
    for f in sorted(glob.glob(".analysis/psdex/c*.txt")):
        lines = io.open(f, encoding="utf-8", errors="replace").read().splitlines()
        cur = None
        name = None
        for line in lines:
            s = line.strip()
            if s.startswith("Class descriptor  :"):
                cur = s.split("'")[1]
                continue
            if cur != desc:
                continue
            if s.startswith("Superclass        :"):
                if "'" in s:
                    superc = s.split("'")[1]
                continue
            if s.startswith("name          :"):
                name = s.split(":", 1)[1].strip().strip("'")
                continue
            if s.startswith("type          :") and ret in s:
                print("%s.%s %s  (%s)" % (desc, name, s.split(":", 1)[1].strip(), f.replace("\\", "/").split("/")[-1]))
                found = True
    if found:
        pass
    desc = superc
