package com.tony.opengbox.core.runtime.crossproc

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.tony.opengbox.core.ContainerEngine

/**
 * 8 个槽位进程的**常驻入口 Service**（在 manifest 里各自声明 `android:process=":gN"`）。
 *
 * 作用：让主进程能把某个 guest 进程"叫起来"并拿到它的 [ProcessAgent]。
 * 没有组件就无法启动进程，所以这一层是跨进程 Service 的前提。
 *
 * 与 GBox 的关系：GBox 用 1,200 个组件桩覆盖这套需求；这里只需要"每进程一个 Service"。
 */
abstract class SlotServiceBase : Service() {
    override fun onBind(intent: Intent?): IBinder {
        val engine = ContainerEngine.get(this)
        val name = com.tony.opengbox.core.runtime.SlotProcesses.currentProcessName(packageName)
        android.util.Log.i("OpenGBoxTrace", "slot service bound: process=$name pid=${android.os.Process.myPid()}")
        return ProcessAgent(engine.services) { android.util.Log.i("OpenGBoxTrace", "agent: $it") }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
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
