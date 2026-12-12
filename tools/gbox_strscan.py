# -*- coding: utf-8 -*-
"""在 dex 里扫可打印字符串（dex 的 string_data 是 MUTF-8，直接扫够用）。"""
import glob
import re
import sys

needles = sys.argv[1:] or ["microg", "removeAccount", "getAccountsByType", "LoginActivity"]
pat = re.compile("|".join(re.escape(n) for n in needles), re.I)

for f in sorted(glob.glob(".analysis/gboxdex/*.dex")):
    data = open(f, "rb").read()
    seen = set()
    for m in re.finditer(rb"[\x20-\x7e]{6,160}", data):
        s = m.group().decode("latin-1")
        if pat.search(s) and s not in seen:
            seen.add(s)
            print("%s  %s" % (f.split("/")[-1], s))
