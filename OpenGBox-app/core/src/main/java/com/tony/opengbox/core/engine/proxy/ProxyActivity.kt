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
    private val guestFinishHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val guestFinishCheck = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            if (guestHost?.isFinishing() == true) {
                Logger.i("guest 异步结束 → 关闭容器代理页")
                finish()
                return
            }
            guestFinishHandler.postDelayed(this, 200)
        }
    }
    /** guest 实例键（结果回传/多开路由用）。 */
    private var guestInstanceKey: String = ""
    private var guestClassName: String? = null
    private val savedGuestPage = "com.tony.opengbox.guestPage"

    /**
     * 画中画承接点（见 [GuestPipBridge]）。
     *
     * guest 的 Activity 没有系统 token，`enterPictureInPictureMode()` 必然失败；
     * 唯一能进 PiP 的是本页这个真实 Activity，所以 guest 的请求在 ATMS 代理里
     * 被改投到这里。
     */
    private val pipTarget = object : com.tony.opengbox.core.engine.systemservice.GuestPipBridge.Target {
        override fun enterPip(params: android.app.PictureInPictureParams?): Boolean {
            val p = params ?: android.app.PictureInPictureParams.Builder().build()
            runOnUiThread {
                runCatching {
                    setPictureInPictureParams(p)
                    if (!enterPictureInPictureMode(p)) {
                        Logger.w("画中画进入被系统拒绝（可能是 manifest 未声明 supportsPictureInPicture）")
                    }
                }.onFailure { Logger.w("画中画进入失败：${it.javaClass.simpleName}: ${it.message}") }
            }
            return true
        }

        override fun updatePipParams(params: android.app.PictureInPictureParams?): Boolean {
            val p = params ?: return false
            runOnUiThread { runCatching { setPictureInPictureParams(p) } }
            return true
        }
    }

    /** guest 的画中画状态变化转发（宿主窗口尺寸/可见性由系统接管）。 */
    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: android.content.res.Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        Logger.i("画中画状态：$isInPictureInPictureMode")
        runCatching { guestHost?.dispatchPipModeChanged(isInPictureInPictureMode, newConfig) }
            .onFailure { Logger.w("画中画状态转发失败：${it.message}") }
    }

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
        val host = guestHost ?: return
        val owner = runCatching { resolveGuest(intent) }.getOrNull() ?: return
        if (owner.first.processKey != guestInstanceKey || owner.second != guestClassName) return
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

    private fun resolveGuest(envelope: Intent): Pair<com.tony.opengbox.core.engine.model.InstalledApp, String?>? {
        val engine = ContainerEngine.get(this)
        if (envelope.hasExtra(PendingIntentRoute.KEY_KIND)) {
            val delivery = PendingIntentProxy.decode(this, envelope, javaClass)
            require(delivery.kind == PendingIntentRoute.ACTIVITY)
            val target = delivery.original.component
            require(target?.className == envelope.getStringExtra(EXTRA_COMPONENT))
            val pm = delivery.instance.packageManager
            val info = if (target != null) pm.getActivityInfo(target, 0) else {
                pm.resolveActivity(delivery.original, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                    ?.activityInfo ?: return null
            }
            delivery.checkAccess(info)
            return delivery.instance.app to info.name
        }
        val pkg = envelope.getStringExtra(EXTRA_PACKAGE) ?: return null
        val app = engine.registry.find(pkg, envelope.getIntExtra(EXTRA_INSTANCE, 1)) ?: return null
        if (app.userId != engine.settings.currentUserId ||
            envelope.getIntExtra(PendingIntentRoute.KEY_USER, app.userId) != app.userId) return null
        val component = envelope.getStringExtra(EXTRA_COMPONENT)?.let {
            val explicit = android.content.ComponentName.unflattenFromString(it)
            if (explicit != null && explicit.packageName != pkg) return null
            explicit?.className ?: it
        }
        val login = LoginActivityProcess.matches(pkg, component)
        val process = envelope.getStringExtra(PendingIntentRoute.KEY_PROCESS)?.takeIf { it.isNotEmpty() }
        if (process != null && !login) return null
        if (login && !envelope.hasExtra(EXTRA_SLOT)) return null
        if (envelope.hasExtra(EXTRA_SLOT)) {
            if (envelope.getStringExtra(PendingIntentRoute.KEY_INSTALLATION).orEmpty() != app.installationId) return null
            val index = envelope.getIntExtra(EXTRA_SLOT, 0)
            if (engine.processSlots.indexOf(app.processKeyFor(process)) != index ||
                javaClass.name != SlotProcesses.activityClassName(index)) return null
            if (login) LoginActivityProcess.bind(this, app, process)
        }
        return app to component
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        com.tony.opengbox.core.engine.systemservice.GuestPipBridge.register(pipTarget)

        // 装框架 Hook（幂等）：guest 的 Activity.startActivity 从这里被接管
        val hook = runCatching { ContainerEngine.get(this).installFrameworkHooks() }.getOrNull()

        val processName = SlotProcesses.currentProcessName(packageName)
        Logger.i("container page in process=$processName (pid=${android.os.Process.myPid()})")

        val root = FrameLayout(this)
        // Guest view state belongs to its own window and class loader.
        root.isSaveFromParentEnabled = false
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
        val typedSender = intent.hasExtra(PendingIntentRoute.KEY_KIND)
        val page = runCatching { resolveGuest(intent) }.getOrNull()
        val app = page?.first

        if (app == null) {
            showDiagnostics(
                title = "容器内没有这个应用",
                message = "包名：$pkg\n请回到首页重新添加。",
                steps = emptyList(),
            )
            return
        }

        // 让这页在系统后台（最近任务）里显示成 **guest 应用自己的一个窗口**：
        // 标题用 guest 的名字，图标用 guest 的图标。GBox 就是这个观感 ——
        // 开一个容器应用，任务列表里多出一个那个应用的窗口。
        applyTaskIdentity(app.displayLabel, app.iconPath)

        val host = GuestActivityHost(this)
        guestHost = host
        guestInstanceKey = app.processKey
        guestClassName = page.second
        if (!typedSender && intent.getBooleanExtra(EXTRA_FROM_PENDING_INTENT, false)) {
            val originalUri = intent.getStringExtra(EXTRA_ORIGINAL_URI)
            val componentHint = intent.getStringExtra(EXTRA_COMPONENT)
            Logger.i(
                "从 PendingIntent 进入容器页（通知点击/按钮）：pkg=$pkg " +
                    "component=$componentHint 带原 Intent=${!originalUri.isNullOrBlank()}",
            )
            // 通知按钮的原语义通常是"后台起 Service / 发广播"，不是打开界面。
            // 能后台执行就直接结束本页，只有目标是 Activity 时才继续往下走。
            val engine = com.tony.opengbox.core.ContainerEngine.get(this)
            val handledInBackground = runCatching {
                engine.dispatchPendingIntent(pkg, originalUri, componentHint, this)
            }.getOrDefault(false)
            if (handledInBackground) {
                Logger.i("PendingIntent：已在容器内后台执行，不打开页面")
                finish()
                return
            }
        }
        val outcome = host.start(
            app = app,
            container = root,
            savedPage = savedInstanceState?.getBundle(savedGuestPage),
            componentOverride = guestClassName,
            originalIntentUri = intent.getStringExtra(EXTRA_ORIGINAL_URI),
            originalIntentEnvelope = intent,
            // 对话框自检：guest 里没有 dialog 主题的页面时，用它验证"居中卡片 + 遮罩"这条路
            forceFloating = intent.getBooleanExtra(EXTRA_TEST_DIALOG, false),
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

        // 画中画自检（调试用）：`--ez opengbox.extra.test_pip true` 启动后 1.5s 自动进小窗。
        // 存在的理由：guest 自己触发画中画需要特定应用，验收时用它确认
        // 「manifest 声明 + 宿主页进 PiP + 状态回传」这条路是通的。
        if (intent.getBooleanExtra(EXTRA_TEST_PIP, false)) {
            window.decorView.postDelayed({
                Logger.i("画中画自检：请求进入画中画")
                pipTarget.enterPip(null)
            }, 1500)
        }

        // SurfaceView 桥自检（调试用）：`--ez opengbox.extra.test_surface true`
        // 造一个"guest 根 + SurfaceView"，走一遍 SurfaceBridge：验证搬家后能拿到真实
        // Surface、能 lockCanvas 画帧、位置映射正确。日志里能看到 surfaceCreated=true。
        if (intent.getBooleanExtra(EXTRA_TEST_SURFACE, false)) {
            window.decorView.postDelayed({ runSurfaceBridgeSelfTest(root) }, 1200)
        }
    }

    /**
     * 窗口身份：把最近任务里的那一条记录改成 guest 应用自己的名字和图标。
     *
     * 系统给每个 task 存一条 TaskDescription，后台（最近任务）就照它渲染。
     * 容器页不写的话，系统拿宿主 Activity 的 label，于是"打开的微信"在后台
     * 看起来还是 OpenGBox；写上之后才是微信自己那个窗口。
     */
    private fun applyTaskIdentity(label: String, iconPath: String?) {
        runCatching {
            val icon = iconPath?.let { path ->
                runCatching { android.graphics.BitmapFactory.decodeFile(path) }.getOrNull()
            }
            // 公开 SDK 只有 `TaskDescription(String)`；带图标的构造器是 @hide，
            // 但它一直是稳定签名（图标 + 标题），拿不到就退回只有标题的版本。
            val desc = icon?.let { bmp ->
                runCatching {
                    val cls = android.app.ActivityManager.TaskDescription::class.java
                    cls.getConstructor(android.graphics.Bitmap::class.java, String::class.java)
                        .newInstance(bmp, label) as android.app.ActivityManager.TaskDescription
                }.getOrNull()
            } ?: android.app.ActivityManager.TaskDescription(label)
            setTaskDescription(desc)
        }.onFailure { Logger.w("任务描述写入失败：${it.javaClass.simpleName}: ${it.message}") }

        runCatching {
            val info = packageManager.getActivityInfo(componentName, 0)
            Logger.i(
                "任务身份：label=$label taskId=$taskId isTaskRoot=$isTaskRoot " +
                    "affinity=${info.taskAffinity} flags=0x${Integer.toHexString(intent.flags)}",
            )
        }
    }

    /**
     * 自检：造一棵"假的 guest 树"（FrameLayout + SurfaceView），跑 SurfaceBridge，
     * 然后往 Surface 上画帧。用来证明「搬进宿主窗口 → 真实图层 → 可见」这条链路成立。
     */
    private fun runSurfaceBridgeSelfTest(container: android.view.ViewGroup) {
        runCatching {
            val overlay = android.widget.FrameLayout(this).apply {
                isClickable = true
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
            }
            container.addView(
                overlay,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            )

            val fakeGuestRoot = android.widget.FrameLayout(this)
            val surfaceView = android.view.SurfaceView(this)
            val lp = android.widget.FrameLayout.LayoutParams(dp(360), dp(200))
            lp.leftMargin = dp(60)
            lp.topMargin = dp(140)
            fakeGuestRoot.addView(surfaceView, lp)

            // TextureView 也走同一条搬运路径（它的画面在硬件层里，软件 canvas 画不出来）
            val textureView = android.view.TextureView(this)
            val lp2 = android.widget.FrameLayout.LayoutParams(dp(360), dp(160))
            lp2.leftMargin = dp(60)
            lp2.topMargin = dp(380)
            fakeGuestRoot.addView(textureView, lp2)
            val w = container.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val h = container.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            fakeGuestRoot.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY),
            )
            fakeGuestRoot.layout(0, 0, w, h)

            val bridge = com.tony.opengbox.core.engine.render.SurfaceBridge(overlay, fakeGuestRoot) {
                Logger.i("surfacetest: $it")
            }
            bridge.sync(fakeGuestRoot)
            Logger.i("surfacetest: bridged=${bridge.bridgedCount()} 子视图数=${fakeGuestRoot.childCount}")

            surfaceView.holder.addCallback(object : android.view.SurfaceHolder.Callback {
                override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                    Logger.i("surfacetest: surfaceCreated=true（图层已由系统创建）")
                    drawFrames(holder)
                }

                override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) {
                    Logger.i("surfacetest: surfaceChanged ${width}x$height")
                }

                override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                    Logger.i("surfacetest: surfaceDestroyed")
                }
            })

            textureView.surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(
                    surfaceTexture: android.graphics.SurfaceTexture,
                    width: Int,
                    height: Int,
                ) {
                    Logger.i("surfacetest: TextureView onSurfaceTextureAvailable ${width}x$height")
                    drawTextureFrames(android.view.Surface(surfaceTexture), width, height)
                }

                override fun onSurfaceTextureSizeChanged(
                    surfaceTexture: android.graphics.SurfaceTexture,
                    width: Int,
                    height: Int,
                ) {
                    Logger.i("surfacetest: TextureView sizeChanged ${width}x$height")
                }

                override fun onSurfaceTextureDestroyed(surfaceTexture: android.graphics.SurfaceTexture): Boolean = true

                override fun onSurfaceTextureUpdated(surfaceTexture: android.graphics.SurfaceTexture) = Unit
            }
        }.onFailure { Logger.w("surfacetest 失败：${it.javaClass.simpleName}: ${it.message}") }
    }

    private fun drawFrames(holder: android.view.SurfaceHolder) {
        val thread = Thread {
            var frame = 0
            while (frame < 600 && !isFinishing) {
                val canvas = runCatching { holder.lockCanvas() }.getOrNull() ?: break
                runCatching {
                    canvas.drawColor(0xFF1565C0.toInt())
                    canvas.drawRect(
                        0f,
                        0f,
                        canvas.width.toFloat() * ((frame % 60) / 60f),
                        canvas.height.toFloat(),
                        android.graphics.Paint().apply { color = 0xFFFFC107.toInt() },
                    )
                }
                runCatching { holder.unlockCanvasAndPost(canvas) }
                frame++
                Thread.sleep(50)
            }
            Logger.i("surfacetest: 画帧结束 frame=$frame")
        }
        thread.isDaemon = true
        thread.start()
    }

    /** TextureView：往它的 Surface 上逐帧画（证明硬件层真的在合成）。 */
    private fun drawTextureFrames(surface: android.view.Surface, width: Int, height: Int) {
        val thread = Thread {
            var frame = 0
            while (frame < 600 && !isFinishing) {
                val canvas = runCatching { surface.lockCanvas(null) }.getOrNull() ?: break
                runCatching {
                    canvas.drawColor(0xFF2E7D32.toInt())
                    canvas.drawRect(
                        0f,
                        0f,
                        width.toFloat() * ((frame % 60) / 60f),
                        height.toFloat(),
                        android.graphics.Paint().apply { color = 0xFFE53935.toInt() },
                    )
                }
                runCatching { surface.unlockCanvasAndPost(canvas) }
                frame++
                Thread.sleep(50)
            }
            runCatching { surface.release() }
            Logger.i("surfacetest: TextureView 画帧结束 frame=$frame")
        }
        thread.isDaemon = true
        thread.start()
    }

    private fun hookLine(hook: com.tony.opengbox.core.engine.systemservice.AmHook.Result?): String = when {
        hook == null -> "\n框架 Hook：安装失败（异常）"
        hook.installed -> "\n框架 Hook：${hook.target} 已接管"
        else -> "\n框架 Hook：不可用（${hook.note}）——多页面跳转将退回单页模式"
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        runCatching { guestHost?.savePage() }
            .onSuccess { page -> if (page != null) outState.putBundle(savedGuestPage, page) }
            .onFailure { Logger.w("保存应用页面失败 ${it.javaClass.simpleName}") }
    }

    override fun onStart() {
        super.onStart()
        guestHost?.restartIfStopped()
    }

    override fun onResume() {
        super.onResume()
        guestHost?.resume()?.let { message ->
            showDiagnostics("容器页面恢复失败", message, emptyList())
            return
        }
        guestFinishHandler.removeCallbacks(guestFinishCheck)
        guestFinishHandler.post(guestFinishCheck)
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
        guestFinishHandler.removeCallbacks(guestFinishCheck)
        guestHost?.pause()
        super.onPause()
    }

    override fun onStop() {
        guestHost?.stop()
        super.onStop()
    }

    override fun onDestroy() {
        guestFinishHandler.removeCallbacks(guestFinishCheck)
        com.tony.opengbox.core.engine.systemservice.GuestPipBridge.unregister(pipTarget)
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

        /** 画中画自检（调试用；guest 侧要触发 PiP 需要特定应用）。 */
        const val EXTRA_TEST_PIP = "opengbox.extra.test_pip"

        /** 对话框形态自检（调试用；guest 里没有 dialog 主题页面时验证布局分支）。 */
        const val EXTRA_TEST_DIALOG = "opengbox.extra.test_dialog"

        /**
         * 这次启动来自 PendingIntent（通知点击 / 通知按钮 / AlarmManager）。
         *
         * `AmHook` 在 guest 创建 PendingIntent 时把目标改成了本页，
         * 原 Intent 通过 [EXTRA_ORIGINAL_URI] 带进来；这个标记只用于日志与诊断。
         */
        const val EXTRA_FROM_PENDING_INTENT = "opengbox.extra.from_pending_intent"

        /** SurfaceView 桥自检（调试用）。 */
        const val EXTRA_TEST_SURFACE = "opengbox.extra.test_surface"
    }
}
