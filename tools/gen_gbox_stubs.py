#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
生成与 GBox（com.vlite.sdk）结构一致的组件桩与槽位进程声明。

依据（来自 .analysis 反编译结果）：
  com/vlite/sdk/proxy/ComponentProxyStubs.java
    - 12 族 × 100 槽 = 1200 个空壳类，命名 <Family><2 位十六进制槽号>（01..64）
      族：Activity / ActivityPortrait / ActivityLandscape / ActivityPIP /
          ActivityPIPPortrait / ActivityPIPLandscape / ActivityDialog /
          ActivityDialogLandscape / Service / ForegroundService /
          TelecomService / ContentProvider
    - 基类 com.vlite.sdk.proxy.i（abstract Activity：onCreate 后要么交给客户端，要么 finishAndRemoveTask）
  AndroidManifest.xml
    - 800 个 activity 元素，android:process=":vlapp01..:vlapp64"、taskAffinity="com.vlite.stub.ta"、
      超长 configChanges、按族给 theme/screenOrientation/supportsPictureInPicture
    - 服务族：Service / ForegroundService / TelecomService；ContentProvider 族

产物：
  OpenGBox-app/core/src/main/java/com/tony/opengbox/core/engine/proxy/ComponentProxyStubs.kt
  OpenGBox-app/core/src/main/AndroidManifest.xml（含 64 个槽位进程 + 1200 个组件桩声明）

用法：
  python tools/gen_gbox_stubs.py
"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE = os.path.join(ROOT, "OpenGBox-app", "core")
PKG = "com.tony.opengbox.core.engine.proxy"
PKG_PATH = os.path.join(CORE, "src", "main", "java", "com", "tony", "opengbox", "core", "engine", "proxy")

SLOTS = 100          # 每族 100 个槽位（与 GBox 的 b = 100 一致）
PROCESSES = 64       # :g1 .. :g64（与 GBox 的 :vlapp01..:vlapp64 一致）

# (族名, 基类, 附加 manifest 属性)
ACTIVITY_FAMILIES = [
    ("Activity", {}),
    ("ActivityPortrait", {"screenOrientation": "portrait"}),
    ("ActivityLandscape", {"screenOrientation": "landscape"}),
    ("ActivityPIP", {"supportsPictureInPicture": "true"}),
    ("ActivityPIPPortrait", {"screenOrientation": "portrait", "supportsPictureInPicture": "true"}),
    ("ActivityPIPLandscape", {"screenOrientation": "landscape", "supportsPictureInPicture": "true"}),
    ("ActivityDialog", {"theme": "@android:style/Theme.Dialog"}),
    ("ActivityDialogLandscape", {"screenOrientation": "landscape", "theme": "@android:style/Theme.Dialog"}),
]
SERVICE_FAMILIES = ["Service", "ForegroundService", "TelecomService"]
PROVIDER_FAMILY = "ContentProvider"

CONFIG_CHANGES = ("mcc|mnc|locale|touchscreen|keyboard|keyboardHidden|navigation|orientation|"
                  "screenLayout|uiMode|screenSize|smallestScreenSize|density|layoutDirection|"
                  "colorMode|fontWeightAdjustment|fontScale")

STUB_CLASS = "com.tony.opengbox.core.engine.proxy.ComponentProxyStubs"


def slot_name(i: int) -> str:
    """GBox 用两位十六进制：01..0f, 10..64（100 = 0x64）。"""
    return "%02x" % i


def gen_kotlin() -> str:
    out = []
    out.append("package %s" % PKG)
    out.append("")
    out.append("/**")
    out.append(" * 与 GBox `com.vlite.sdk.proxy.ComponentProxyStubs` **结构一致**的组件桩容器。")
    out.append(" *")
    out.append(" * 12 族 × %d 槽 = %d 个空壳类，命名 `<族><两位十六进制槽号>`（01..%s）。" % (SLOTS, 12 * SLOTS, slot_name(SLOTS)))
    out.append(" * 由 `tools/gen_gbox_stubs.py` 生成，**不要手改**。")
    out.append(" *")
    out.append(" * 用途：这些类只是 manifest 里的占位，让系统有真实组件可以启动；")
    out.append(" * 真正的 guest 组件由容器在 `StubActivityBase` / `StubServiceBase` 里替换。")
    out.append(" */")
    out.append("object ComponentProxyStubs {")
    out.append("    /** 族起始下标（与 GBox 的 a = 1 对齐）。 */")
    out.append("    const val FAMILY_START = 1")
    out.append("")
    out.append("    /** 每族槽位数（与 GBox 的 b = 100 对齐）。 */")
    out.append("    const val SLOT_COUNT = %d" % SLOTS)
    out.append("")
    out.append("    /** 族名清单（顺序与 stubId 编码一致）。 */")
    out.append("    val FAMILIES: List<String> = listOf(")
    names = [f[0] for f in ACTIVITY_FAMILIES] + SERVICE_FAMILIES + [PROVIDER_FAMILY]
    for n in names:
        out.append('        "%s",' % n)
    out.append("    )")
    out.append("")

    for fam, _ in ACTIVITY_FAMILIES:
        for i in range(1, SLOTS + 1):
            out.append("    class %s%s : StubActivityBase()" % (fam, slot_name(i)))
    for fam in SERVICE_FAMILIES:
        for i in range(1, SLOTS + 1):
            out.append("    class %s%s : StubServiceBase()" % (fam, slot_name(i)))
    for i in range(1, SLOTS + 1):
        out.append("    class %s%s : StubContentProvider()" % (PROVIDER_FAMILY, slot_name(i)))

    out.append("}")
    out.append("")
    return "\n".join(out)


def gen_manifest() -> str:
    parts = []
    parts.append('<?xml version="1.0" encoding="utf-8"?>')
    parts.append('<manifest xmlns:android="http://schemas.android.com/apk/res/android">')
    parts.append("")
    parts.append("    <!--")
    parts.append("      结构与 GBox `AndroidManifest.xml` 对齐：")
    parts.append("      - %d 个槽位进程 `:g1..:g%d`（对应 GBox 的 `:vlapp01..:vlapp64`）" % (PROCESSES, PROCESSES))
    parts.append("      - %d 个组件桩（12 族 × %d 槽），族/命名/配置项与 " % (12 * SLOTS, SLOTS))
    parts.append("        `com.vlite.sdk.proxy.ComponentProxyStubs` 一一对应")
    parts.append("    -->")
    parts.append("    <application>")

    parts.append("        <!-- 槽位进程入口页 + 槽位服务（跨进程中转的落点） -->")
    for i in range(1, PROCESSES + 1):
        parts.append('        <activity android:name=".engine.proxy.Slot%dActivity" android:exported="false" '
                     'android:process=":g%d" android:theme="@android:style/Theme.DeviceDefault.NoActionBar" />' % (i, i))
    for i in range(1, PROCESSES + 1):
        parts.append('        <service android:name=".engine.servicehook.SlotService%d" android:exported="false" '
                     'android:process=":g%d" />' % (i, i))
    for i in range(1, PROCESSES + 1):
        parts.append('        <receiver android:name=".engine.systemservice.SlotReceiver%d" android:exported="false" '
                     'android:process=":g%d" />' % (i, i))

    parts.append("")
    parts.append("        <!-- 组件桩：8 个 Activity 族 -->")
    for fam, extra in ACTIVITY_FAMILIES:
        for i in range(1, SLOTS + 1):
            proc = ":g%d" % (((i - 1) % PROCESSES) + 1)
            attrs = [
                'android:name="%s$%s%s"' % (STUB_CLASS, fam, slot_name(i)),
                'android:exported="false"',
                'android:process="%s"' % proc,
                'android:taskAffinity="com.tony.opengbox.stub.ta"',
                'android:configChanges="%s"' % CONFIG_CHANGES,
            ]
            attrs.append('android:theme="%s"' % extra.get("theme", "@android:style/Theme.DeviceDefault.NoActionBar"))
            if "screenOrientation" in extra:
                attrs.append('android:screenOrientation="%s"' % extra["screenOrientation"])
            if "supportsPictureInPicture" in extra:
                attrs.append('android:supportsPictureInPicture="true"')
            parts.append("        <activity %s />" % " ".join(attrs))

    parts.append("")
    parts.append("        <!-- 组件桩：3 个 Service 族 + ContentProvider 族 -->")
    for fam in SERVICE_FAMILIES:
        for i in range(1, SLOTS + 1):
            proc = ":g%d" % (((i - 1) % PROCESSES) + 1)
            parts.append('        <service android:name="%s$%s%s" android:exported="false" '
                         'android:process="%s" />' % (STUB_CLASS, fam, slot_name(i), proc))
    for i in range(1, SLOTS + 1):
        proc = ":g%d" % (((i - 1) % PROCESSES) + 1)
        parts.append('        <provider android:name="%s$%s%s" android:exported="false" '
                     'android:authorities="com.tony.opengbox.stub.p%02x" android:process="%s" />'
                     % (STUB_CLASS, PROVIDER_FAMILY, slot_name(i), i, proc))

    parts.append("")
    parts.append("        <!-- 进程启动引导：对应 GBox 由 SDK Provider 自动初始化 -->")
    parts.append("        <provider android:name=".engine.proxy.ContainerBootProvider" android:authorities="com.tony.opengbox.boot" android:exported="false" />")

    parts.append("        <!-- 跨进程 Service 中转站（宿主主进程） -->")
    parts.append('        <service android:name=".runtime.crossproc.ContainerBrokerService" android:exported="false" />')
    parts.append("")
    parts.append("        <!-- 悬浮球（宿主 SYSTEM_ALERT_WINDOW） -->")
    parts.append('        <service android:name=".overlay.FloatingDockService" android:exported="false" '
                 'android:foregroundServiceType="specialUse" />')
    parts.append("")
    parts.append("        <!-- 无障碍代理（系统绑定的宿主服务） -->")
    parts.append('        <service android:name=".access.AccessibilityBridgeService" android:exported="false" '
                 'android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">')
    parts.append("            <intent-filter>")
    parts.append('                <action android:name="android.accessibilityservice.AccessibilityService" />')
    parts.append("            </intent-filter>")
    parts.append('            <meta-data android:name="android.accessibilityservice" '
                 'android:resource="@xml/opengbox_accessibility" />')
    parts.append("        </service>")
    parts.append("    </application>")
    parts.append("")
    parts.append("</manifest>")
    parts.append("")
    return "\n".join(parts)


def main():
    os.makedirs(PKG_PATH, exist_ok=True)

    kt_path = os.path.join(PKG_PATH, "ComponentProxyStubs.kt")
    with open(kt_path, "w", encoding="utf-8", newline="\n") as f:
        f.write(gen_kotlin())
    print("written", kt_path)

    manifest_path = os.path.join(CORE, "src", "main", "AndroidManifest.xml")
    with open(manifest_path, "w", encoding="utf-8", newline="\n") as f:
        f.write(gen_manifest())
    print("written", manifest_path)

    # 槽位进程入口页 / 服务类：按 PROCESSES 数量生成
    slot_act = os.path.join(CORE, "src", "main", "java", "com", "tony", "opengbox", "core", "runtime",
                            "SlotActivities.kt")
    body = ["package com.tony.opengbox.core.runtime", "", "/**",
            " * %d 个槽位进程入口页（与 SlotProcesses.COUNT 一致，由 tools/gen_gbox_stubs.py 生成）。" % PROCESSES,
            " *", " * 每个类在 manifest 里声明 `android:process=\" :gN\"`，内容继承 [ProxyActivity]。".strip(),
            " * 与 GBox 的 `:vlappNN` 一一对应。", " */", ""]
    for i in range(1, PROCESSES + 1):
        body.append("class Slot%dActivity : com.tony.opengbox.core.engine.proxy.ProxyActivity()" % i)
        body.append("")
    with open(slot_act, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(body))
    print("written", slot_act)

    slot_svc = os.path.join(CORE, "src", "main", "java", "com", "tony", "opengbox", "core", "runtime",
                            "crossproc", "SlotServices.kt")
    svc = ["package com.tony.opengbox.core.engine.servicehook", "",
           "/**",
           " * %d 个槽位常驻 Service（与 SlotProcesses.COUNT 一致，由 tools/gen_gbox_stubs.py 生成）。" % PROCESSES,
           " *",
           " * 作用：跨进程 bind 时用它把目标进程叫起来，onBind 返回该进程的 ProcessAgent。",
           " */",
           "abstract class SlotServiceBase : android.app.Service() {",
           "    override fun onBind(intent: android.content.Intent?): android.os.IBinder {",
           "        val engine = com.tony.opengbox.core.ContainerEngine.get(this)",
           "        val name = com.tony.opengbox.core.engine.proxy.SlotProcesses.currentProcessName(packageName)",
           "        android.util.Log.i(\"OpenGBoxTrace\", \"slot service bound: process=$name pid=${android.os.Process.myPid()}\")",
           "        return ProcessAgent(engine.services) { android.util.Log.i(\"OpenGBoxTrace\", \"agent: $it\") }",
           "    }",
           "",
           "    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int =",
           "        START_STICKY",
           "}",
           ""]
    for i in range(1, PROCESSES + 1):
        svc.append("class SlotService%d : SlotServiceBase()" % i)
        svc.append("")
    with open(slot_svc, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(svc))
    print("written", slot_svc)

    print("total stubs = %d, processes = %d" % (12 * SLOTS, PROCESSES))


if __name__ == "__main__":
    main()
