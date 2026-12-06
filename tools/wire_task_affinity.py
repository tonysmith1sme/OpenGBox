# -*- coding: utf-8 -*-
"""给容器里的每个组件桩写上独立的 taskAffinity —— 让 guest 应用在系统后台
（最近任务 / recents）里显示为**它自己的一个窗口**，而不是全都挤在 OpenGBox 这一个任务里。

GBox 的行为对照：在 GBox 里开任意应用，手机的任务列表里会多出一个该应用自己的窗口
（图标、名字都是那个应用），GBox 本体是另一个窗口。

原理：
  - 每个 Activity 的 taskAffinity 决定它落在哪个 task 里；
  - 启动时带 FLAG_ACTIVITY_NEW_TASK，系统会去找「affinity 相同的已有 task」，
    找到就把它提到前台，找不到就新建一个；
  - recents 里每条记录来自一个 task，标题/图标由 setTaskDescription 决定。

所以：槽位页 `SlotN` → `com.tony.opengbox.win.gN`；
      组件桩 `ActivityNN`（真正承载 guest 页面的那一族）→ `com.tony.opengbox.win.aNN`；
      其余族（对话框/画中画/横竖屏）→ `com.tony.opengbox.win.<族名>`（同族共用一个窗口）。
"""
import io
import re
import sys

MANIFEST = r"E:\OpenGBox\OpenGBox-app\core\src\main\AndroidManifest.xml"
AFFINITY_PREFIX = "com.tony.opengbox.win."

slot_re = re.compile(r"\.engine\.proxy\.Slot(\d+)Activity")
stub_re = re.compile(r"\.engine\.proxy\.ComponentProxyStubs\$([A-Za-z]+)([0-9a-f]{2})")
activity_re = re.compile(r"<activity\b[^>]*?/>", re.S)


def affinity_for(block: str):
    m = slot_re.search(block)
    if m:
        return "%sg%s" % (AFFINITY_PREFIX, m.group(1))
    m = stub_re.search(block)
    if m:
        family, slot = m.group(1), m.group(2)
        if family == "Activity":
            return "%sa%s" % (AFFINITY_PREFIX, slot)
        return "%s%s" % (AFFINITY_PREFIX, family.lower())
    return None


def main():
    with io.open(MANIFEST, "r", encoding="utf-8") as f:
        src = f.read()

    if "com.tony.opengbox.win." in src:
        print("already wired")
        return 0

    stats = {"slot": 0, "stub": 0, "other": 0}

    def repl(m):
        block = m.group(0)
        if "taskAffinity" in block:
            return block
        aff = affinity_for(block)
        if aff is None:
            stats["other"] += 1
            return block
        if slot_re.search(block):
            stats["slot"] += 1
        else:
            stats["stub"] += 1
        extra = ' android:taskAffinity="%s"' % aff
        # 容器页一律 standard：singleTask 会把 guest 的启动语义搞乱
        if "launchMode" not in block:
            extra += ' android:launchMode="standard"'
        return block.replace("/>", extra + " />", 1) if block.endswith("/>") else block

    out = activity_re.sub(repl, src)
    with io.open(MANIFEST, "w", encoding="utf-8", newline="\n") as f:
        f.write(out)
    print("slot=%d stub=%d other=%d" % (stats["slot"], stats["stub"], stats["other"]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
