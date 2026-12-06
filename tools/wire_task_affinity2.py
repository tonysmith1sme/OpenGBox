# -*- coding: utf-8 -*-
"""第二遍：把 800 个组件桩共享的 `com.tony.opengbox.stub.ta` 拆成每槽一个 affinity。

第一遍只补了槽位页（SlotN）。真正的 guest 页面跑在 `ComponentProxyStubs$Activity<hh>` 上，
而这 800 个桩原本**共用同一个** affinity → 所有 guest 页面永远落在同一个 task 里，
系统后台只能看到一个窗口。这里让每个槽位一个窗口。
"""
import io
import re

MANIFEST = r"E:\OpenGBox\OpenGBox-app\core\src\main\AndroidManifest.xml"
stub_re = re.compile(r"ComponentProxyStubs\$([A-Za-z]+)([0-9a-f]{2})")
activity_re = re.compile(r"<activity\b[^>]*?/>", re.S)

count = {"activity": 0, "other": 0}


def repl(m):
    block = m.group(0)
    sm = stub_re.search(block)
    if not sm:
        return block
    family, slot = sm.group(1), sm.group(2)
    if family == "Activity":
        aff = "com.tony.opengbox.win.a%s" % slot
        count["activity"] += 1
    else:
        aff = "com.tony.opengbox.win.%s" % family.lower()
        count["other"] += 1
    block = re.sub(r'android:taskAffinity="[^"]*"', 'android:taskAffinity="%s"' % aff, block)
    if "launchMode" not in block:
        block = block.replace("/>", ' android:launchMode="standard" />', 1)
    return block


with io.open(MANIFEST, "r", encoding="utf-8") as f:
    src = f.read()

out = activity_re.sub(repl, src)

with io.open(MANIFEST, "w", encoding="utf-8", newline="\n") as f:
    f.write(out)

print(count)
