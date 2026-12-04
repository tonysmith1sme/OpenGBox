package com.tony.opengbox.core.engine.proxy

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.systemservice.*
import com.tony.opengbox.core.engine.server.virtualservice.*
import com.tony.opengbox.core.engine.logger.Logger

/**
 * 容器代理 Activity（槽位入口页 [Slot1Activity] 等的父类）。
 *
 * - 正常路径：把容器库里的 guest Activity 跑在代理页里（见 [GuestActivityHost]），并把生命周期转发给它；
 * - 多页面：AM 代理（`hook/AmHook`）把 guest 的 `startActivity` 改写成"再开一个本页"，
 *   目标组件通过 [EXTRA_COMPONENT]、原始 Intent 通过 [EXTRA_ORIGINAL_URI] 传进来；
 * - 多进程：子类在 manifest 里各自声明 `android:process=":gN"`，于是 guest 跑在独立进程；
 * - 失败路径：把每一步的诊断信息显示出来（哪一步挂了、异常类型、message）。
 */
open class ProxyActivity : Activity() {

    private var guestHost: GuestActivityHost? = null
    private var container: FrameLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 装框架 Hook（幂等）：guest 的 Activity.startActivity 从这里被接管
        val hook = runCatching { ContainerEngine.get(this).installFrameworkHooks() }.getOrNull()

        val processName = SlotProcesses.currentProcessName(packageName)
        Logger.i("container page in process=$processName (pid=${android.os.Process.myPid()})")

        val root = FrameLayout(this)
        setContentView(root)

        val pkg = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()
        val instanceId = intent.getIntExtra(EXTRA_INSTANCE, 1)
        val app = runCatching {
            val registry = ContainerEngine.get(this).registry
            registry.find(pkg, instanceId) ?: registry.find(pkg)
        }.getOrNull()

        if (app == null) {
            showDiagnostics(
                title = "容器内没有这个应用",
                message = "包名：$pkg\n请回到首页重新添加。",
                steps = emptyList(),
            )
            return
        }

        val host = GuestActivityHost(this)
        guestHost = host
        val outcome = host.start(
            app = app,
            container = root,
            componentOverride = intent.getStringExtra(EXTRA_COMPONENT),
            originalIntentUri = intent.getStringExtra(EXTRA_ORIGINAL_URI),
        )
        if (!outcome.ok) {
            showDiagnostics(
                title = "无法以容器模式运行",
                message = outcome.message + hookLine(hook),
                steps = outcome.steps,
            )
        }
    }

    private fun hookLine(hook: com.tony.opengbox.core.engine.systemservice.AmHook.Result?): String = when {
        hook == null -> "\n框架 Hook：安装失败（异常）"
        hook.installed -> "\n框架 Hook：${hook.target} 已接管"
        else -> "\n框架 Hook：不可用（${hook.note}）——多页面跳转将退回单页模式"
    }

    override fun onResume() {
        super.onResume()
        guestHost?.resume()
    }

    override fun onPause() {
        guestHost?.pause()
        super.onPause()
    }

    override fun onStop() {
        guestHost?.stop()
        super.onStop()
    }

    override fun onDestroy() {
        guestHost?.destroy()
        guestHost = null
        super.onDestroy()
    }

    override fun onBackPressed() {
        // guest 页面自己处理返回：交给 guest 的 onBackPressed，它若是 finish() 就跟着结束本页
        val handled = guestHost?.let { it.back() } ?: false
        if (handled) return
        val finishing = guestHost?.isFinishing() ?: true
        if (finishing) {
            super.onBackPressed()
        } else {
            finish()
        }
    }

    private fun showDiagnostics(title: String, message: String, steps: List<String>) {
        val body = buildString {
            appendLine(message)
            if (steps.isNotEmpty()) {
                appendLine()
                appendLine("执行步骤：")
                steps.forEachIndexed { i, s -> appendLine("${i + 1}. $s") }
            }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(48), dp(24), dp(24))
        }
        content.addView(TextView(this).apply {
            text = title
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.START
        })
        content.addView(TextView(this).apply {
            text = body
            textSize = 14f
            setPadding(0, dp(12), 0, 0)
        })
        content.addView(
            Button(this).apply {
                text = "关闭"
                setOnClickListener { finish() }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(20) },
        )

        container?.removeAllViews()
        setContentView(ScrollView(this).apply { addView(content) })
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_PACKAGE = "opengbox.extra.package"
        const val EXTRA_COMPONENT = "opengbox.extra.component"
        const val EXTRA_LABEL = "opengbox.extra.label"
        const val EXTRA_APK = "opengbox.extra.apk"

        /** AM 代理把原始 Intent 序列化后放这里（`Intent.toUri` / `parseUri` 往返）。 */
        const val EXTRA_ORIGINAL_URI = "opengbox.extra.original_uri"

        /** 该页承载的槽位（决定落在哪个 `:gN` 进程）。 */
        const val EXTRA_SLOT = "opengbox.extra.slot"

        /** 多开实例号（1 = 原实例）。 */
        const val EXTRA_INSTANCE = "opengbox.extra.instance"
    }
}
