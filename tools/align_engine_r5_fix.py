#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R5 收尾：把重新生成的槽位类搬到 engine/ 下，并修正 manifest 里的类名。"""

import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE = os.path.join(ROOT, "OpenGBox-app", "core")
JAVA = os.path.join(CORE, "src", "main", "java", "com", "tony", "opengbox", "core")


def read(p):
    with open(p, encoding="utf-8") as f:
        return f.read()


def write(p, s):
    os.makedirs(os.path.dirname(p), exist_ok=True)
    with open(p, "w", encoding="utf-8", newline="\n") as f:
        f.write(s)


# 1) SlotActivities.kt → engine/proxy
src = os.path.join(JAVA, "runtime", "SlotActivities.kt")
if os.path.exists(src):
    text = read(src)
    text = re.sub(r"^package\s+[\w.]+", "package com.tony.opengbox.core.engine.proxy", text, count=1, flags=re.M)
    if "import com.tony.opengbox.core.engine.proxy.ProxyActivity" in text:
        text = text.replace("import com.tony.opengbox.core.engine.proxy.ProxyActivity\n", "")
    write(os.path.join(JAVA, "engine", "proxy", "SlotActivities.kt"), text)
    os.remove(src)
    print("SlotActivities.kt -> engine/proxy")

# 2) SlotServices.kt → engine/servicehook
src2 = os.path.join(JAVA, "runtime", "crossproc", "SlotServices.kt")
if os.path.exists(src2):
    text = read(src2)
    text = re.sub(r"^package\s+[\w.]+", "package com.tony.opengbox.core.engine.servicehook", text, count=1, flags=re.M)
    text = text.replace("com.tony.opengbox.core.runtime.SlotProcesses", "com.tony.opengbox.core.engine.proxy.SlotProcesses")
    text = text.replace("com.tony.opengbox.core.runtime.crossproc.", "com.tony.opengbox.core.engine.servicehook.")
    text = text.replace("com.tony.opengbox.core.runtime.", "com.tony.opengbox.core.engine.proxy.")
    write(os.path.join(JAVA, "engine", "servicehook", "SlotServices.kt"), text)
    os.remove(src2)
    print("SlotServices.kt -> engine/servicehook")

# 3) manifest 类名
mf = os.path.join(CORE, "src", "main", "AndroidManifest.xml")
text = read(mf)
text = re.sub(r"\.runtime\.Slot(\d+)Activity", r".engine.proxy.Slot\1Activity", text)
text = re.sub(r"\.runtime\.crossproc\.SlotService", r".engine.servicehook.SlotService", text)
write(mf, text)
print("manifest class names fixed")

# 4) 清空目录
for d in (os.path.join(JAVA, "runtime", "crossproc"), os.path.join(JAVA, "runtime")):
    if os.path.isdir(d) and not os.listdir(d):
        os.rmdir(d)
        print("removed empty dir", os.path.relpath(d, JAVA))
