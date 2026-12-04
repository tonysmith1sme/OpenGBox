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
import com.tony.opengbox.core.engine.gms.proxy.TracingConnection
import com.tony.opengbox.core.engine.gms.proxy.TraceSink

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
}
