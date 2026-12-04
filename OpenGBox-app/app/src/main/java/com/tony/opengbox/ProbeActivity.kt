package com.tony.opengbox

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.app.Activity
import com.tony.opengbox.core.engine.trace.TracingConnection
import com.tony.opengbox.core.engine.trace.TraceSink

/**
 * 协议抓取探针（M2.5 真机用）。
 *
 * 直接向设备上的官方 GMS 绑定若干服务 action，记录：
 * - 是否绑定成功 / 返回的 Binder 接口描述符（这是实现桩 Binder 的关键）；
 * - 之后 Play Core 等客户端每次 transact 的 code 与 parcel 预览（由 [TracingConnection] 记录）。
 *
 * 不主动发送任何 transact，避免干扰 GMS 服务。
 */
class ProbeActivity : Activity() {

    private val actions = listOf(
        "com.google.android.play.core.integrity.service.START",
        "com.google.android.play.core.expressintegrityservice.START",
        "com.google.android.gms.safetynet.service.START",
        "com.google.android.gms.droidguard.service.START",
        "com.google.android.gms.auth.api.signin.service.START",
        "com.google.android.gms.common.service.START",
    )

    private val lines = mutableListOf<String>()
    private lateinit var sink: TraceSink
    private lateinit var output: TextView
    private val connections = mutableMapOf<String, ServiceConnection>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 真机验证入口（R29）：adb 直接触发容器导入，绕开文件选择器
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.import <apk 绝对路径>
        val importPath = intent?.getStringExtra("probe.import")
        if (!importPath.isNullOrEmpty()) {
            runGuestImport(importPath)
            return
        }
        // adb 无法启动 exported=false 的 SlotNActivity，这里提供与点图标等价的入口：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.launch <包名>
        val launchPkg = intent?.getStringExtra("probe.launch")
        if (!launchPkg.isNullOrEmpty()) {
            runGuestLaunch(launchPkg)
            return
        }
        sink = TraceSink(this, "probe")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }
        root.addView(TextView(this).apply {
            text = "GMS Binder 协议探针"
            textSize = 22f
            gravity = Gravity.START
        })
        output = TextView(this).apply { textSize = 12f }
        root.addView(output)
        root.addView(Button(this).apply {
            text = "开始探测"
            setOnClickListener { probe() }
        })
        setContentView(ScrollView(this).apply { addView(root) })

        append("日志文件：${sink.path()}")
        probe()
    }

    private fun probe() {
        actions.forEach { action ->
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    val desc = runCatching { service?.interfaceDescriptor }.getOrNull()
                    append("✓ $action\n   component=${name?.flattenToShortString()}\n   descriptor=$desc")
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    append("✗ 断开 $action")
                }
            }
            val tracing = TracingConnection(conn, action, sink)
            connections[action] = tracing
            val intent = Intent(action).setPackage("com.google.android.gms")
            val ok = runCatching { bindService(intent, tracing, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
            append("bind $action → $ok")
        }
    }

    private fun append(text: String) {
        lines += text
        output.text = lines.joinToString("\n")
        sink.write(text)
    }

    override fun onDestroy() {
        connections.values.forEach { runCatching { unbindService(it) } }
        connections.clear()
        super.onDestroy()
    }

    /** 把指定 APK 导入容器（供 device_verify / 手工 adb 触发）。 */
    private fun runGuestImport(path: String) {
        Thread {
            val outcome = runCatching {
                kotlinx.coroutines.runBlocking {
                    com.tony.opengbox.core.ContainerEngine.get(this@ProbeActivity)
                        .installer.installFile(java.io.File(path))
                }
            }
            com.tony.opengbox.core.engine.logger.Logger.i("probe.import: $outcome")
            runOnUiThread { finish() }
        }.start()
    }


    /** 按包名启动容器内的应用（等价于首页点图标）。 */
    private fun runGuestLaunch(pkg: String) {
        val engine = com.tony.opengbox.core.ContainerEngine.get(this)
        val app = engine.registry.find(pkg)
        if (app == null) {
            com.tony.opengbox.core.engine.logger.Logger.i("probe.launch: 容器里没有 $pkg")
            finish()
            return
        }
        val r = runCatching { engine.runtime.launch(app) }
        com.tony.opengbox.core.engine.logger.Logger.i("probe.launch: ${app.packageName} → $r")
        finish()
    }

}
