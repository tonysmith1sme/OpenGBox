# -*- coding: utf-8 -*-
"""列出所有直接继承 Application 的类，以及它们的接口（找 @HiltAndroidApp 的标记接口）。"""
import glob
import io

files = sorted(glob.glob(".analysis/psdex/c*.txt"))
for f in files:
    lines = io.open(f, encoding="utf-8", errors="replace").read().splitlines()
    cur = None
    superc = None
    ifaces = []
    mode = 0
    for line in lines:
        s = line.strip()
        if s.startswith("Class descriptor  :"):
            if superc == "Landroid/app/Application;":
                print("%s %s ifaces=%s" % (f.replace("\\", "/").split("/")[-1], cur, ifaces))
            cur = s.split("'")[1]
            superc = None
            ifaces = []
            mode = 0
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
            if "'" in s:
                ifaces.append(s.split("'")[1])
    if superc == "Landroid/app/Application;":
        print("%s %s ifaces=%s" % (f.replace("\\", "/").split("/")[-1], cur, ifaces))
