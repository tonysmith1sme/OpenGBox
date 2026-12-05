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
import android.content.Intent
import com.tony.opengbox.core.engine.server.virtualservice.ActivityResultRouter

/**
 * 容器代理 Activity（槽位入口页 [Slot1Activity] 等的父类）。
 *
 * - 正常路径：把容器库里的 guest Activity 跑在代理页里（见 [GuestActivityHost]），并把生命周期转发给它；
 * - 多页面：AM 代理（`hook/AmHook`）把 guest 的 `startActivity` 改写成"再开一个本页"，
 *   目标组件通过 [EXTRA_COMPONENT]、原始 Intent 通过 [EXTRA_ORIGINAL_URI] 传进来；
 * - 多进程：子类在 manifest 里各自声明 `android:process=":gN"`，于是 guest 跑在独立进程；
 * - 失败路径：把每一步的诊断信息显示出来（哪一步挂了、异常类型、message）。
 */
open class ProxyActivity : androidx.activity.ComponentActivity() {

    private var guestHost: GuestActivityHost? = null
    /** guest 实例键（结果回传/多开路由用）。 */
    private var guestInstanceKey: String = ""

    /**
     * 系统回调 → guest 的结果回传（R25）。
     *
     * `requestCode` 是 R24 编码过的全局号；解出后交给发起它的 guest 实例。
     * 若发起页面已销毁（dropPendingResults 已清），这里取不到，直接丢弃 —— 不能投给新页面。
     */
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val host = guestHost ?: return
        val pending = host.takePendingResult(requestCode)
        if (pending == null) {
            // 不是容器内跳转的回传 —— 那就是 guest 拉起的**系统 UI**（文件选择器、
            // 账号选择、拍照、系统浏览器…）。这类请求走 AmHook 的 PassThrough 分支，
            // requestCode 原样透传，所以这里直接按原号回传给 guest。
            //
            // 之前这里直接丢弃，导致「能弹出选择器、选完拿不到结果」。
            Logger.i("onActivityResult：系统 UI 回传 code=$requestCode result=$resultCode，转发给 guest")
            runCatching {
                host.dispatchResult(requestCode, resultCode, data)
            }.onFailure { Logger.w("系统 UI 结果回传失败：${it.message}") }
            return
        }
        Logger.i(
            "onActivityResult：${pending.instanceKey} code=${pending.guestRequestCode} " +
                "result=$resultCode，data=${if (ActivityResultRouter.shouldForwardData(resultCode)) "有" else "无"}",
        )
        runCatching {
            host.dispatchResult(pending.guestRequestCode, resultCode, data)
        }.onFailure { Logger.w("结果回传失败：${it.javaClass.simpleName}: ${it.message}") }
    }

    /**
     * 配置变更（横竖屏 / 密度 / 语言）转发给 guest。
     *
     * 配合 manifest 上的 `android:configChanges`：不加这两半的话，转屏会重建本页，
     * guest 的页面状态、滚动位置、播放进度全部丢失。
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val host = guestHost ?: return
        runCatching { host.dispatchConfigurationChanged(newConfig) }
            .onFailure { Logger.w("配置变更分发失败：${it.message}") }
    }

    /** 系统回调 → guest 的 onNewIntent（launchMode 复用时走这里）。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val host = guestHost ?: return
        Logger.i("onNewIntent：${intent.component?.className}")
        runCatching { host.dispatchNewIntent(intent) }
            .onFailure { Logger.w("onNewIntent 分发失败：${it.message}") }
    }

    /** 启动目标页并登记回传（供 guest 的 startActivityForResult 使用）。 */
    fun startGuestForResult(intent: Intent, guestRequestCode: Int): Boolean = runCatching {
        val code = guestHost?.registerForResult(guestInstanceKey, guestRequestCode) ?: return false
        startActivityForResult(intent, code)
        true
    }.getOrDefault(false)
    private var container: FrameLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 装框架 Hook（幂等）：guest 的 Activity.startActivity 从这里被接管
        val hook = runCatching { ContainerEngine.get(this).installFrameworkHooks() }.getOrNull()

        val processName = SlotProcesses.currentProcessName(packageName)
        Logger.i("container page in process=$processName (pid=${android.os.Process.myPid()})")

        val root = FrameLayout(this)
        setContentView(root)
        // 容器异常被容忍后，让本页重新测量/绘制（否则宿主首帧可能不提交，停在系统 splash）
        // 窗口 attach 检查：没有应用窗口时，屏幕上是壁纸/系统图层（之前所有"黑屏"都是这个）
        window.decorView.post {
            runCatching {
                Logger.i(
                    "窗口 attach 检查: attached=" + window.decorView.isAttachedToWindow +
                        " hasWindowFocus=" + window.decorView.hasWindowFocus() +
                        " w=" + window.decorView.width + " h=" + window.decorView.height +
                        " children=" + (window.decorView as? android.view.ViewGroup)?.childCount,
                )
            }
        }
        ContainerEngine.get(this).recoveryHook = {
            runOnUiThread {
                runCatching {
                    window?.decorView?.requestLayout()
                    window?.decorView?.invalidate()
                    root.requestLayout()
                    root.invalidate()
                }
            }
        }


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
        Logger.i("start outcome ok=" + outcome.ok + " msg=" + outcome.message)
        outcome.steps.forEach { Logger.i("  step: " + it) }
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

    /**
     * 键盘事件转发。
     *
     * guest 的窗口不在 WMS 里，拿不到任何输入事件，所以硬键盘（以及
     * `adb shell input text` 注入的按键）只会打到宿主窗口。这里统一转给 guest 视图树，
     * WebView 输入框、EditText 才有反应。
     *
     * 触摸走 [GuestRenderView] 的绘制桥，键盘走这里，两条输入路径都补齐。
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val handled = guestHost?.dispatchKeyEvent(event) ?: false
        return handled || super.dispatchKeyEvent(event)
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
