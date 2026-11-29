package com.tony.opengbox.core.runtime

import android.app.Activity
import android.content.ComponentName
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 容器代理 Activity（里程碑 M1 的"占位但真实"实现）。
 *
 * 它做的不是假动作：会在**当前进程**里用 `PathClassLoader` 尝试加载 guest APK 的目标 Activity 类，
 * 把结果如实显示出来 —— 这验证了"私有目录里的 APK 能被加载"这一容器前提。
 *
 * M2 会把这里替换成真正的组件代理（Instrumentation 注入 + Context 伪造 + 资源注入）。
 */
class ProxyActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pkg = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()
        val component = intent.getStringExtra(EXTRA_COMPONENT).orEmpty()
        val label = intent.getStringExtra(EXTRA_LABEL).orEmpty()
        val apkPath = intent.getStringExtra(EXTRA_APK).orEmpty()

        val probe = GuestLoader.probe(apkPath, component, classLoader)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(32), dp(24), dp(24))
        }

        root.addView(title(if (label.isBlank()) pkg else label))
        root.addView(body("包名：$pkg"))
        root.addView(body("组件：${ComponentName.unflattenFromString(component)?.flattenToShortString() ?: component}"))
        root.addView(body("APK：$apkPath"))
        root.addView(body(if (probe.ok) "✓ ${probe.message}" else "✗ ${probe.message}"))

        root.addView(
            body(
                "\n当前为里程碑 M1：已完成 APK 私有化、解析与类加载验证；\n" +
                    "组件代理（Activity/Service/Provider + 系统服务 Hook）将在 M2 接入。"
            ).apply { setTextColor(0xFF6750A4.toInt()) }
        )

        root.addView(
            Button(this).apply {
                text = "关闭"
                setOnClickListener { finish() }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(24) }
        )

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun title(text: String) = TextView(this).apply {
        this.text = text
        textSize = 22f
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.START
    }

    private fun body(text: String) = TextView(this).apply {
        this.text = text
        textSize = 14f
        setPadding(0, dp(8), 0, 0)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_PACKAGE = "opengbox.extra.package"
        const val EXTRA_COMPONENT = "opengbox.extra.component"
        const val EXTRA_LABEL = "opengbox.extra.label"
        const val EXTRA_APK = "opengbox.extra.apk"
    }
}
