package com.tony.opengbox.core.engine.servicehook

import com.tony.opengbox.core.engine.logger.Logger

/**
 * 64 个槽位常驻 Service（与 SlotProcesses.COUNT 一致，由 tools/gen_gbox_stubs.py 生成）。
 *
 * 作用：跨进程 bind 时用它把目标进程叫起来，onBind 返回该进程的 ProcessAgent。
 */
abstract class SlotServiceBase : android.app.Service() {
    override fun onBind(intent: android.content.Intent?): android.os.IBinder {
        val engine = com.tony.opengbox.core.ContainerEngine.get(this)
        val name = com.tony.opengbox.core.engine.proxy.SlotProcesses.currentProcessName(packageName)
        Logger.i("slot service bound: process=$name pid=${android.os.Process.myPid()}")
        // **槽进程也必须装框架 Hook**。
        //
        // 之前只在 ProxyActivity（承载界面的进程）里装，槽进程里的 AMS 是真实实现。
        // 后果：guest 的 Service 跑在槽进程里，它调 `ActivityManager.getRunningAppProcesses`
        // 拿到的是宿主包名，microG 的 `PackageUtils.packageFromProcessId` 于是返回
        // `com.tony.opengbox`，身份校验失败：
        //   SecurityException: UID [10051] is not related to packageName [com.android.vending]
        // Play Store 调任何 GMS 服务都退化成 "API is not available"。
        runCatching { engine.installFrameworkHooks() }
            .onFailure { Logger.i("slot service: 框架 Hook 安装失败 ${it.javaClass.simpleName}: ${it.message}") }
        return ProcessAgent(engine, javaClass.name) { Logger.i("agent: $it") }
    }

    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int {
        if (intent == null || !intent.hasExtra(com.tony.opengbox.core.engine.systemservice.PendingIntentRoute.KEY_KIND)) {
            return START_STICKY
        }
        com.tony.opengbox.core.engine.systemservice.PendingServiceDelivery.start(this, intent, startId)
        return START_NOT_STICKY
    }
}

class SlotService1 : SlotServiceBase()

class SlotService2 : SlotServiceBase()

class SlotService3 : SlotServiceBase()

class SlotService4 : SlotServiceBase()

class SlotService5 : SlotServiceBase()

class SlotService6 : SlotServiceBase()

class SlotService7 : SlotServiceBase()

class SlotService8 : SlotServiceBase()

class SlotService9 : SlotServiceBase()

class SlotService10 : SlotServiceBase()

class SlotService11 : SlotServiceBase()

class SlotService12 : SlotServiceBase()

class SlotService13 : SlotServiceBase()

class SlotService14 : SlotServiceBase()

class SlotService15 : SlotServiceBase()

class SlotService16 : SlotServiceBase()

class SlotService17 : SlotServiceBase()

class SlotService18 : SlotServiceBase()

class SlotService19 : SlotServiceBase()

class SlotService20 : SlotServiceBase()

class SlotService21 : SlotServiceBase()

class SlotService22 : SlotServiceBase()

class SlotService23 : SlotServiceBase()

class SlotService24 : SlotServiceBase()

class SlotService25 : SlotServiceBase()

class SlotService26 : SlotServiceBase()

class SlotService27 : SlotServiceBase()

class SlotService28 : SlotServiceBase()

class SlotService29 : SlotServiceBase()

class SlotService30 : SlotServiceBase()

class SlotService31 : SlotServiceBase()

class SlotService32 : SlotServiceBase()

class SlotService33 : SlotServiceBase()

class SlotService34 : SlotServiceBase()

class SlotService35 : SlotServiceBase()

class SlotService36 : SlotServiceBase()

class SlotService37 : SlotServiceBase()

class SlotService38 : SlotServiceBase()

class SlotService39 : SlotServiceBase()

class SlotService40 : SlotServiceBase()

class SlotService41 : SlotServiceBase()

class SlotService42 : SlotServiceBase()

class SlotService43 : SlotServiceBase()

class SlotService44 : SlotServiceBase()

class SlotService45 : SlotServiceBase()

class SlotService46 : SlotServiceBase()

class SlotService47 : SlotServiceBase()

class SlotService48 : SlotServiceBase()

class SlotService49 : SlotServiceBase()

class SlotService50 : SlotServiceBase()

class SlotService51 : SlotServiceBase()

class SlotService52 : SlotServiceBase()

class SlotService53 : SlotServiceBase()

class SlotService54 : SlotServiceBase()

class SlotService55 : SlotServiceBase()

class SlotService56 : SlotServiceBase()

class SlotService57 : SlotServiceBase()

class SlotService58 : SlotServiceBase()

class SlotService59 : SlotServiceBase()

class SlotService60 : SlotServiceBase()

class SlotService61 : SlotServiceBase()

class SlotService62 : SlotServiceBase()

class SlotService63 : SlotServiceBase()

class SlotService64 : SlotServiceBase()
