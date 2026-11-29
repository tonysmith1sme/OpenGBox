package com.tony.opengbox.core.runtime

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

/**
 * 容器代理 Activity。
 *
 * - 正常路径：把容器库里的 guest Activity 跑在代理页里（见 [GuestActivityHost]），并把生命周期转发给它；
 * - 失败路径：把每一步的诊断信息显示出来（哪一步挂了、异常类型、message），方便继续做 M2。
 */
class ProxyActivity : Activity() {

    private var guestHost: GuestActivityHost? = null
    private var container: FrameLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this)
        setContentView(root)

        val pkg = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()
        val app = runCatching { ContainerEngine.get(this).registry.find(pkg) }.getOrNull()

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
        val outcome = host.start(app, root)
        if (!outcome.ok) {
            showDiagnostics(
                title = "无法以容器模式运行",
                message = outcome.message,
                steps = outcome.steps,
            )
        }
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
            appendLine()
            appendLine("M2 说明：当前为“单 Activity + 独立 Resources”的最小容器；")
            appendLine("startActivity 跳转、Service/Provider、系统服务 Hook 在后续步骤接入。")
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
    }
}
