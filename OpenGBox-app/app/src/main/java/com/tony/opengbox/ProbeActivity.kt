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
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            intent.getBooleanExtra("probe.cleanupHostSessions", false)) {
            val installer = packageManager.packageInstaller
            val targets = installer.mySessions.filter { it.appPackageName == "com.xingin.xhs" }
            targets.forEach { installer.abandonSession(it.sessionId) }
            com.tony.opengbox.core.engine.logger.Logger.i("host placeholder cleanup abandoned=${targets.size}")
            finish()
            return
        }

        // 真机验证入口（R29）：adb 直接触发容器导入，绕开文件选择器
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.import <apk 绝对路径>
        val importPath = intent?.getStringExtra("probe.import")
        if (!importPath.isNullOrEmpty()) {
            runGuestImport(importPath)
            return
        }
        // adb 无法启动 exported=false 的 SlotNActivity，这里提供与点图标等价的入口：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.launch <包名>
        // 账号写路径验证（容器账号存储 + IAccountManager 接管）：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.addAccount test@example.com
        val addAccount = intent?.getStringExtra("probe.addAccount")
        if (!addAccount.isNullOrEmpty()) {
            runAddAccount(addAccount)
            return
        }
        // 走一遍真实的 AccountManager.getAuthToken（验证我们回的 token 能被系统侧拿到）：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity \
        //     --es probe.getToken "test@example.com|com.google|oauth2:https://www.googleapis.com/auth/googleplay"
        val getToken = intent?.getStringExtra("probe.getToken")
        if (!getToken.isNullOrEmpty()) {
            val parts = getToken.split('|')
            if (parts.size >= 3) {
                val account = android.accounts.Account(parts[0], parts[1])
                val manager = android.accounts.AccountManager.get(this)
                manager.getAuthToken(
                    account,
                    parts[2],
                    null,
                    true,
                    object : android.accounts.AccountManagerCallback<android.os.Bundle> {
                        override fun run(accountManagerFuture: android.accounts.AccountManagerFuture<android.os.Bundle>) {
                            val result = runCatching { accountManagerFuture.result }.getOrNull()
                            val token = result?.getString(android.accounts.AccountManager.KEY_AUTHTOKEN)
                            val intent = result?.getParcelable<android.content.Intent>(
                                android.accounts.AccountManager.KEY_INTENT,
                            )
                            com.tony.opengbox.core.engine.logger.Logger.i(
                                "probe.getToken: token=${token ?: "null"} " +
                                    "intent=${intent?.component?.flattenToShortString() ?: "null"}",
                            )
                        }
                    },
                    null,
                )
            } else {
                com.tony.opengbox.core.engine.logger.Logger.i("probe.getToken: 参数格式应为 name|type|tokenType")
            }
            finish()
            return
        }
        // 给容器账号写一个 token（验证 getAuthToken 的"有 token 就直接回"分支）：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity \
        //     --es probe.setToken "test@example.com|com.google|oauth2:scope|ya29.fake"
        val setToken = intent?.getStringExtra("probe.setToken")
        if (!setToken.isNullOrEmpty()) {
            val parts = setToken.split('|')
            if (parts.size >= 4) {
                val engine = com.tony.opengbox.core.ContainerEngine.get(this)
                val account = android.accounts.Account(parts[0], parts[1])
                engine.containerAccounts.setToken(account, parts[2], parts[3])
                com.tony.opengbox.core.engine.logger.Logger.i(
                    "probe.setToken: ${parts[0]}/${parts[1]} ${parts[2]} → ${parts[3].take(8)}…",
                )
            } else {
                com.tony.opengbox.core.engine.logger.Logger.i("probe.setToken: 参数格式应为 name|type|tokenType|token")
            }
            finish()
            return
        }
        // 账号读路径闭环验证：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.listAccounts 1
        if (intent?.getStringExtra("probe.listAccounts") != null) {
            runListAccounts()
            return
        }
        // APKMirror 可抓性验证：普通 HTTP 一律 403（Cloudflare），这里试 WebView
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.apkmirror 1
        if (intent?.getStringExtra("probe.apkmirror") != null) {
            runApkMirrorProbe()
            return
        }
        // 安装包解析验证（含容器格式）：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.inspect /data/local/tmp/x.xapk
        val inspectPath = intent?.getStringExtra("probe.inspect")
        if (!inspectPath.isNullOrEmpty()) {
            runInspect(inspectPath)
            return
        }
        // 资源解析自检（定位 Play Store 首页崩溃：AnimatorInflater 取不到 animator 资源）
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.res com.android.vending
        val resPkg = intent?.getStringExtra("probe.res")
        if (!resPkg.isNullOrEmpty()) {
            runResProbe(resPkg)
            return
        }
        // 隐藏 API 反射自检（定位 ServiceDispatcher$InnerConnection.connected 取不到的根因）：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.hidden 1
        if (intent?.getStringExtra("probe.hidden") != null) {
            runHiddenApiProbe()
            return
        }
        // 直接在自己的进程里发一个 HTTPS 请求（判断"连不上网"到底是不是容器造成的）：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.http 1
        if (intent?.getStringExtra("probe.http") != null) {
            runHttpProbe()
            return
        }
        // 伪造开关读改（做"伪装是否影响联网"这类对照实验用）：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.spoof connectivity off
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.spoof dump
        val spoofArg = intent?.getStringExtra("probe.spoof")
        if (!spoofArg.isNullOrEmpty()) {
            runSpoofToggle(spoofArg, intent?.getStringExtra("probe.value"))
            return
        }
        // ActivityThread 托管开关（GBox 默认开的就是这条：Instrumentation 代理 newActivity）：
        //   --ez probe.hosting true|false
        if (intent?.hasExtra("probe.hosting") == true) {
            val on = intent.getBooleanExtra("probe.hosting", false)
            com.tony.opengbox.core.ContainerEngine.get(this).settings.activityThreadHosting = on
            com.tony.opengbox.core.engine.logger.Logger.i("probe.hosting: activityThreadHosting=$on")
            finish()
            return
        }
        val launchPkg = intent?.getStringExtra("probe.launch")
        if (!launchPkg.isNullOrEmpty()) {
            val component = intent?.getStringExtra("probe.component")
            // probe.data：把 data URI 一并送进容器页。
            // 用途：microG 的商店跳板 com.android.vending.mgc 只看 getIntent().getData()，
            // 没有 data 就只拉起 microG 设置；带 data 才会转发到真正的商店界面。
            //   --es probe.data 'https://play.google.com/store/apps'
            runGuestLaunch(launchPkg, component, intent?.getStringExtra("probe.data"))
            return
        }
        // PendingIntent 改写验证（通知点击/按钮能回容器的前提）：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.pendingintent com.google.android.gms
        val piPkg = intent?.getStringExtra("probe.pendingintent")
        if (!piPkg.isNullOrEmpty()) {
            runPendingIntentProbe(piPkg)
            return
        }
        // 走真实启动路径（Slot 进程）打开容器应用，用于验证"进程相关的隔离"（剪贴板/网络）：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.launchslot com.google.android.gms
        val slotPkg = intent?.getStringExtra("probe.launchslot")
        if (!slotPkg.isNullOrEmpty()) {
            val engine = com.tony.opengbox.core.ContainerEngine.get(this)
            val app = engine.registry.find(slotPkg)
            if (app == null) {
                com.tony.opengbox.core.engine.logger.Logger.i("probe.launchslot: 容器里没有 $slotPkg")
            } else {
                val result = engine.runtime.launch(app)
                com.tony.opengbox.core.engine.logger.Logger.i("probe.launchslot: $result")
            }
            finish()
            return
        }
        // 通知渠道透传验证：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.channel com.google.android.gms \
        //       --es probe.channelId chat --es probe.importance 4 --es probe.channelName "消息"
        val channelPkg = intent?.getStringExtra("probe.channel")
        if (!channelPkg.isNullOrEmpty()) {
            runChannelProbe(
                pkg = channelPkg,
                channelId = intent?.getStringExtra("probe.channelId") ?: "probe",
                importance = intent?.getStringExtra("probe.importance")?.toIntOrNull() ?: 3,
                name = intent?.getStringExtra("probe.channelName") ?: "探针渠道",
            )
            return
        }
        // 跨进程剪贴板验证（依次打开两个容器应用，第二个应能读到第一个写的内容）：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.clipboardflow 1
        if (intent?.getStringExtra("probe.clipboardflow") != null) {
            val engine = com.tony.opengbox.core.ContainerEngine.get(this)
            val first = engine.registry.find("com.google.android.gms")
            val second = engine.registry.find("com.android.vending")
            if (first == null || second == null) {
                com.tony.opengbox.core.engine.logger.Logger.i("probe.clipboardflow: 容器里缺测试应用")
                finish()
                return
            }
            com.tony.opengbox.core.engine.logger.Logger.i(
                "probe.clipboardflow: 先开 ${first.packageName}（:g${first.slot}）",
            )
            val r1 = engine.runtime.launch(first)
            com.tony.opengbox.core.engine.logger.Logger.i("probe.clipboardflow: 第一个结果 $r1")
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                com.tony.opengbox.core.engine.logger.Logger.i(
                    "probe.clipboardflow: 再开 ${second.packageName}（:g${second.slot}）",
                )
                val r2 = engine.runtime.launch(second)
                com.tony.opengbox.core.engine.logger.Logger.i("probe.clipboardflow: 第二个结果 $r2")
            }, 12_000)
            return
        }
        // 跨应用 provider 验证：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.providercall com.google.android.gsf.gservices
        val providerAuthority = intent?.getStringExtra("probe.providercall")
        if (!providerAuthority.isNullOrEmpty()) {
            runProviderCallProbe(providerAuthority)
            return
        }
        // 自更新链路验证（真打 GitHub API）：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.update 1
        if (intent?.hasExtra("probe.update") == true) {
            runUpdateProbe()
            return
        }
        // PendingIntent 分流验证（通知按钮的后台语义）：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.pidispatch com.google.android.gms
        val piDispatchPkg = intent?.getStringExtra("probe.pidispatch")
        if (!piDispatchPkg.isNullOrEmpty()) {
            runPendingDispatchProbe(piDispatchPkg)
            return
        }
        // 崩溃记录链路验证：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.crashrecord 1
        val clipboardCmd = intent?.getStringExtra("probe.clipboard")
        if (!clipboardCmd.isNullOrEmpty()) {
            runClipboardProbe(clipboardCmd)
            return
        }
        if (intent?.getStringExtra("probe.crashrecord") != null) {
            com.tony.opengbox.core.diagnostics.CrashReporter.init(this)
            repeat(3) {
                com.tony.opengbox.core.diagnostics.CrashReporter.record(
                    error = IllegalStateException("probe crash #$it"),
                    phase = "probe",
                )
            }
            com.tony.opengbox.core.engine.logger.Logger.i(
                "probe.crashrecord: 已写入 3 条（Top1 应为 ×3）",
            )
            finish()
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

    /**
     * 走一遍 `AccountManager.addAccountExplicitly`，验证容器的账号写路径是否真的落地。
     * 宿主系统没有 `com.google` 的 authenticator，正常会被系统拒绝；被容器接管后应当成功。
     */
    private fun runAddAccount(name: String) {
        Thread {
            val report = runCatching {
                // 本入口独立于容器页启动，必须先装框架 Hook（含 IAccountManager 接管），
                // 否则 addAccountExplicitly 会直接打到系统，得到 SecurityException。
                com.tony.opengbox.core.ContainerEngine.get(this@ProbeActivity).installFrameworkHooks()
                val am = android.accounts.AccountManager.get(this@ProbeActivity)
                val account = android.accounts.Account(name, "com.google")
                val ok = am.addAccountExplicitly(
                    account,
                    "probe-password",
                    android.os.Bundle().apply {
                        putString("probe", "1")
                    },
                )
                val token = am.peekAuthToken(account, "oauth2:https://www.googleapis.com/auth/googleplay")
                val engine = com.tony.opengbox.core.ContainerEngine.get(this@ProbeActivity)
                val stored = engine.containerAccounts.list().map { it.name }
                "addAccountExplicitly=$ok peekToken=${token ?: "null"} containerAccounts=$stored"
            }
            com.tony.opengbox.core.engine.logger.Logger.i("probe.addAccount: $report")
            runOnUiThread { finish() }
        }.start()
    }

    /**
     * 验证账号"读"路径：先写一个账号 + token，再用 `AccountManager` 读回来。
     * 这一步通，说明 microG 判断"已登录"的依据（`getAccountsByType`）在容器里成立。
     */
    private fun runListAccounts() {
        Thread {
            val report = runCatching {
                com.tony.opengbox.core.ContainerEngine.get(this@ProbeActivity).installFrameworkHooks()
                val am = android.accounts.AccountManager.get(this@ProbeActivity)
                val account = android.accounts.Account("readback@example.com", "com.google")
                val added = am.addAccountExplicitly(account, "pw", null)
                val tokenType = "oauth2:https://www.googleapis.com/auth/googleplay"
                val tokenSet = runCatching { am.setAuthToken(account, tokenType, "probe-token-123") }.isSuccess
                val byType = am.getAccountsByType("com.google").map { it.name }
                val all = am.getAccounts().map { it.name }
                val peeked = runCatching { am.peekAuthToken(account, tokenType) }.getOrNull()
                "added=$added tokenSet=$tokenSet byType=$byType all=$all peek=$peeked"
            }
            com.tony.opengbox.core.engine.logger.Logger.i("probe.listAccounts: $report")
            runOnUiThread { finish() }
        }.start()
    }

    /**
     * 验证 WebView 能否通过 APKMirror 的 Cloudflare 校验。
     *
     * 目的：确认"真 Chrome 内核 + JS 执行"这条路能拿到页面 HTML，
     * 从而决定引导页的 Play Store 下载是否用 WebView 抓取来实现。
     */
    private fun runApkMirrorProbe() {
        val url = "https://www.apkmirror.com/apk/google-inc/google-play-store/"
        val web = android.webkit.WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString =
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                    "Chrome/126.0.0.0 Mobile Safari/537.36"
            webViewClient = object : android.webkit.WebViewClient() {
                override fun onPageFinished(view: android.webkit.WebView, pageUrl: String) {
                    view.evaluateJavascript(
                        "(function(){var h=document.documentElement.outerHTML;" +
                            "var r=(h.match(/google-play-store-[0-9]+-[0-9]+-[0-9]+-release/g)||[]).length;" +
                            "var d=(h.match(/android-apk-download/g)||[]).length;" +
                            "var c=h.indexOf('Just a moment')>=0?1:0;" +
                            "var t=(h.match(/cf-browser-verification|challenge-platform|cf_chl/g)||[]).length;" +
                            "return h.length+'|release='+r+'|dl='+d+'|challenge='+c+'|cfmark='+t;})()",
                    ) { value ->
                        val cookies = android.webkit.CookieManager.getInstance().getCookie(pageUrl)
                        com.tony.opengbox.core.engine.logger.Logger.i(
                            "probe.apkmirror: result=$value url=$pageUrl " +
                                "cookie=${cookies?.take(80) ?: "none"}",
                        )
                        finish()
                    }
                }

                override fun onReceivedError(
                    view: android.webkit.WebView,
                    request: android.webkit.WebResourceRequest,
                    error: android.webkit.WebResourceError,
                ) {
                    com.tony.opengbox.core.engine.logger.Logger.i(
                        "probe.apkmirror: error ${error.errorCode} ${error.description}",
                    )
                }
            }
        }
        web.loadUrl(url)
        com.tony.opengbox.core.engine.logger.Logger.i("probe.apkmirror: loading $url")
    }

    /**
     * 只解析不安装：把一个文件交给 ApkInspector，打印"体检报告"。
     *
     * 用来验证容器格式（.apks / .xapk / .apkm / .apkx）在**解析层**也被支持，
     * 而不只是安装路径。
     */
    private fun runInspect(path: String) {
        Thread {
            val file = java.io.File(path)
            val result = runCatching {
                com.tony.opengbox.core.ContainerEngine.get(this@ProbeActivity)
                    .inspector.inspect(file)
            }
            val text = when (val r = result.getOrNull()) {
                is com.tony.opengbox.core.installer.InspectResult.Ok ->
                    "OK pkg=${r.info.packageName} version=${r.info.versionName}(${r.info.versionCode}) " +
                        "minSdk=${r.info.minSdk} targetSdk=${r.info.targetSdk} abi=${r.info.abi} " +
                        "size=${r.info.sizeBytes} icon=${r.info.icon != null} " +
                        "sig=${r.info.signatures.size} launch=${r.info.launchComponent}"

                is com.tony.opengbox.core.installer.InspectResult.Error ->
                    "ERROR ${r.reason}"

                null -> "EXCEPTION ${result.exceptionOrNull()?.javaClass?.simpleName}"
            }
            com.tony.opengbox.core.engine.logger.Logger.i(
                "probe.inspect ${file.name} (${file.length()} bytes): $text",
            )
            runOnUiThread { finish() }
        }.start()
    }

    /**
     * 资源解析自检：用**和运行时同一套**（新 AssetManager + addAssetPath + host 配置）
     * 打开容器里的 APK，逐个探测关键资源 id。
     *
     * 背景：Play Store 首页崩在
     * `Resources$NotFoundException: Resource ID #0x7f0800e6`（AnimatorInflater 加载
     * AnimatedVectorDrawable 的 animator）。这里把"APK 里的表到底能不能被我们的
     * Resources 读到"单独验证一次，避免和 guest 代码路径混在一起判断。
     */
    /**
     * 从**本进程**发一个真实 HTTPS 请求。
     *
     * 用来把"连不上网"这件事拆成两层：
     * - 本进程（宿主，没装任何 connectivity hook）能不能连上？
     * - 容器里跑 Play Store 时能不能连上？
     *
     * 两边结果一样就说明不是容器的伪装造成的。
     */
    private fun runHttpProbe() {
        Thread {
            val urls = listOf(
                "https://play-fe.googleapis.com/fdfe/selfUpdate",
                "https://play.googleapis.com/play/log/timestamp",
            )
            val sb = StringBuilder("\n  HTTP 自检（宿主进程，无容器伪装）")
            urls.forEach { u ->
                val t0 = System.currentTimeMillis()
                val r = runCatching {
                    val conn = java.net.URL(u).openConnection() as java.net.HttpURLConnection
                    conn.connectTimeout = 8000
                    conn.readTimeout = 8000
                    conn.requestMethod = "GET"
                    conn.connect()
                    val code = conn.responseCode
                    conn.disconnect()
                    code
                }
                val ms = System.currentTimeMillis() - t0
                sb.append("\n  ").append(u).append(" → ")
                sb.append(
                    r.map { "HTTP $it（$ms ms）" }
                        .getOrElse { "${it.javaClass.simpleName}: ${it.message?.take(140)}（$ms ms）" },
                )
            }
            sb.append("\n  DNS: ")
            sb.append(
                runCatching {
                    java.net.InetAddress.getByName("play-fe.googleapis.com").hostAddress
                }.getOrElse { "解析失败 ${it.javaClass.simpleName}" },
            )
            com.tony.opengbox.core.engine.logger.Logger.i(sb.toString())
        }.start()
    }

    /**
     * 容器伪造开关的读/改。
     *
     * 用途：做"关闭某项伪装"的对照实验 —— 例如判断 Play Store 连不上网
     * 到底是不是 `ConnectivitySpoofer` 造成的。改完必须重启容器进程才生效
     * （开关在 `SpoofRuntime.installGuestServices` 里一次性读取）。
     *
     * ```
     * adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.spoof dump
     * adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.spoof connectivity --es probe.value off
     * ```
     */
    private fun runSpoofToggle(name: String, value: String?) {
        val s = com.tony.opengbox.core.storage.AppSettings(this)
        fun onOff(v: String?) = when (v?.lowercase()) {
            "off", "false", "0" -> false
            "on", "true", "1" -> true
            else -> null
        }
        if (name == "dump") {
            com.tony.opengbox.core.engine.logger.Logger.i(
                "probe.spoof: connectivity=${s.spoofConnectivity} wifi=${s.spoofWifi} " +
                    "location=${s.spoofLocation} telephony=${s.spoofTelephony} " +
                    "clipboard=${s.spoofClipboard} storage=${s.spoofStorage} " +
                    "bluetooth=${s.spoofBluetooth} shortcut=${s.spoofShortcut}",
            )
            finish()
            return
        }
        val v = onOff(value)
        if (v == null) {
            com.tony.opengbox.core.engine.logger.Logger.i("probe.spoof: $name 需要 --es probe.value on|off")
            finish()
            return
        }
        when (name.lowercase()) {
            "connectivity" -> s.spoofConnectivity = v
            "wifi" -> s.spoofWifi = v
            "location" -> s.spoofLocation = v
            "telephony" -> s.spoofTelephony = v
            "clipboard" -> s.spoofClipboard = v
            "storage" -> s.spoofStorage = v
            "bluetooth" -> s.spoofBluetooth = v
            "shortcut" -> s.spoofShortcut = v
            else -> {
                com.tony.opengbox.core.engine.logger.Logger.i("probe.spoof: 未知开关 $name")
                finish()
                return
            }
        }
        com.tony.opengbox.core.engine.logger.Logger.i("probe.spoof: $name → $v（重启容器进程后生效）")
        finish()
    }

    /**
     * 隐藏 API 反射自检。
     *
     * 容器里 bindService 的"连接回调"由我们在宿主机进程手工触发，调用的是
     * `android.app.LoadedApk$ServiceDispatcher$InnerConnection.connected(ComponentName, IBinder)`。
     * 真机上这条反射报 `NoSuchMethodException`——被 hidden-api 拦下的成员在反射里
     * 就是"不存在"。这里确认拦截是否成立，以及 `VMRuntime.setHiddenApiExemptions("L")`
     * 是否能把整片黑名单放开。
     */
    private fun runHiddenApiProbe() {
        Thread {
            val sb = StringBuilder("\n  hidden-api probe")
            fun describe(step: String, block: () -> Any?) {
                val r = runCatching(block)
                sb.append("\n  ").append(step).append(" → ")
                sb.append(
                    r.map { "ok: $it" }
                        .getOrElse { "${it.javaClass.simpleName}: ${it.message}" },
                )
            }
            listOf(
                "android.app.LoadedApk\$ServiceDispatcher\$InnerConnection",
                "android.app.IServiceConnection",
                "android.app.IServiceConnection\$Stub",
                "dalvik.system.VMRuntime",
            ).forEach { n -> describe("forName $n") { Class.forName(n).name } }
            val innerName = "android.app.LoadedApk\$ServiceDispatcher\$InnerConnection"
            val findConnected = {
                Class.forName(innerName)
                    .getMethod(
                        "connected",
                        android.content.ComponentName::class.java,
                        android.os.IBinder::class.java,
                    ).toGenericString()
            }
            describe("getMethod connected(CN,Binder)") { findConnected() }
            describe("declaredMethods connected/dead") {
                Class.forName(innerName).declaredMethods
                    .filter { it.name.contains("connected") || it.name.contains("dead") }
                    .joinToString("; ") {
                        it.name + "(" + it.parameterTypes.joinToString(",") { p -> p.simpleName } + ")"
                    }
            }
            describe("VMRuntime.setHiddenApiExemptions(L)") {
                val vm = Class.forName("dalvik.system.VMRuntime")
                val get = vm.getDeclaredMethod("getRuntime").apply { isAccessible = true }
                val rt = get.invoke(null)
                val m = vm.getDeclaredMethod("setHiddenApiExemptions", Array<String>::class.java)
                    .apply { isAccessible = true }
                m.invoke(rt, arrayOf("L"))
                "invoked"
            }
            describe("getMethod connected after exemption") { findConnected() }
            com.tony.opengbox.core.engine.logger.Logger.i(sb.toString())
        }.start()
    }

    private fun runResProbe(pkg: String) {
        Thread {
            val apk = java.io.File(filesDir, "container/users/0/apps/$pkg/base.apk")
            val sb = StringBuilder()
            sb.append("\n  apk=${apk.absolutePath} exists=${apk.exists()} size=${apk.length()}")
            val probeIds = listOf(0x7f0800e6, 0x7f08031b, 0x7f0803a4, 0x7f0803a3)
            val res = runCatching {
                val am = android.content.res.AssetManager::class.java
                    .getDeclaredConstructor().newInstance()
                val add = android.content.res.AssetManager::class.java
                    .getMethod("addAssetPath", String::class.java)
                sb.append("\n  cookie=${runCatching { add.invoke(am, apk.absolutePath) }.getOrNull()}")
                android.content.res.Resources(am, resources.displayMetrics, resources.configuration)
            }.getOrElse {
                sb.append("\n  Resources 构建失败 ${it.javaClass.simpleName}: ${it.message}")
                null
            }
            if (res != null) {
                sb.append("\n  config=${res.configuration}")
                probeIds.forEach { id ->
                    val type = runCatching { res.getResourceTypeName(id) }
                        .getOrElse { "${it.javaClass.simpleName}: ${it.message}" }
                    val anim = runCatching { res.getAnimation(id); "ok" }
                        .getOrElse { it.javaClass.simpleName }
                    val drawable = runCatching { res.getDrawable(id, null); "ok" }
                        .getOrElse { it.javaClass.simpleName }
                    sb.append(
                        "\n  %08x type=%s animator=%s drawable=%s"
                            .format(id, type, anim, drawable),
                    )
                }
            }
            // 配置敏感性：同一个 APK、同一批 id，换 Resources 的 configuration 再试一遍
            // （容器里 guest 的 Resources 是用宿主 Application 的 metrics/config 建的，
            //  和 Activity 的可能不是同一份 —— Play Store 崩的就是这种"看起来能读、实际读不到"）
            val configs = listOf(
                "activity" to resources.configuration,
                "application" to applicationContext.resources.configuration,
                "default" to android.content.res.Configuration(),
            )
            configs.forEach { (name, cfg) ->
                val r = runCatching {
                    val am2 = android.content.res.AssetManager::class.java
                        .getDeclaredConstructor().newInstance()
                    android.content.res.AssetManager::class.java
                        .getMethod("addAssetPath", String::class.java)
                        .invoke(am2, apk.absolutePath)
                    android.content.res.Resources(am2, resources.displayMetrics, cfg)
                }.getOrNull()
                if (r == null) {
                    sb.append("\n  [$name] Resources 构建失败")
                    return@forEach
                }
                val anim = runCatching { r.getAnimation(0x7f0800e6); "ok" }
                    .getOrElse { "${it.javaClass.simpleName}:${it.message}" }
                val draw = runCatching { r.getDrawable(0x7f08031b, null); "ok" }
                    .getOrElse { "${it.javaClass.simpleName}:${it.message}" }
                sb.append("\n  [$name] getAnimation(0x7f0800e6)=$anim getDrawable(0x7f08031b)=$draw")
            }
            com.tony.opengbox.core.engine.logger.Logger.i("probe.res:$sb")
            runOnUiThread { finish() }
        }.start()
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


    /**
     * 按包名启动容器内的应用（等价于首页点图标）。
     *
     * `probe.component` 可指定具体 Activity（ADB 无法模拟 guest 内部的点击时很有用）：
     * ```
     * adb shell am start -n com.tony.opengbox/.ProbeActivity \
     *   --es probe.launch com.google.android.gms \
     *   --es probe.component org.microg.gms.auth.login.LoginActivity
     * ```
     */
    /**
     * PendingIntent 改写探针。
     *
     * 容器页里的 guest 创建 PendingIntent 时，`AmHook` 会把目标改写成"打开容器页"，
     * 否则系统发送时找不到 guest 组件（点通知/点按钮没有任何反应）。
     * 这里用同样的调用形态触发一次，结果看 engine.log 里的 "PendingIntent 改写" 行。
     */
    private fun runPendingIntentProbe(pkg: String) {
        val host = com.tony.opengbox.core.ContainerEngine.get(this)
        val app = host.registry.find(pkg)
        com.tony.opengbox.core.engine.logger.Logger.i(
            "probe.pendingintent: 开始（pkg=$pkg 在容器里=${app != null}）",
        )
        runCatching {
            // 改写发生在 guest 进程里，所以必须先把 AM 代理装上
            host.installFrameworkHooks()
        }.onFailure {
            com.tony.opengbox.core.engine.logger.Logger.w("probe.pendingintent: 装 Hook 失败 ${it.message}")
        }
        val guestIntent = Intent().apply {
            component = android.content.ComponentName(pkg, "$pkg.probe.NotificationTarget")
            action = "com.tony.opengbox.probe.PENDING_INTENT"
            putExtra("probe.payload", 42)
        }
        val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or
            android.app.PendingIntent.FLAG_IMMUTABLE
        val pi = runCatching { android.app.PendingIntent.getActivity(this, 0, guestIntent, flags) }
            .getOrNull()
        com.tony.opengbox.core.engine.logger.Logger.i(
            "probe.pendingintent: 已创建 pi=${pi != null}（若改写生效，engine.log 里应出现 PendingIntent 改写 → 容器页）",
        )
        finish()
    }

    /**
     * 剪贴板隔离的"宿主侧"验证：本页在**主进程**（没装剪贴板代理），读到的必须是真实剪贴板。
     *
     * 用法：
     *   --es probe.clipboard set   → 写入 HOST-MARK 并打印
     *   --es probe.clipboard read  → 只读并打印
     * 配合容器页的自检（guest 侧写入 container-only），可以证明两边互不可见。
     */
    private fun runClipboardProbe(cmd: String) {
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        if (cmd == "set") {
            runCatching {
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("opengbox-probe", "HOST-MARK"))
            }
        }
        val current = runCatching {
            cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        }.getOrNull()
        // Android 10+ 后台应用读剪贴板一律返回 null，所以"读到空"不能区分"没写"和"没权限读"。
        // 真正可靠的判据是**服务有没有被换掉**：宿主进程必须是真实 BinderProxy。
        val binderInfo = runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val binder = sm.getMethod("getService", String::class.java)
                .invoke(null, "clipboard") as? android.os.IBinder
            val local = binder?.queryLocalInterface("android.content.IClipboard")
            "binder=${binder?.javaClass?.simpleName} 本地代理=${local != null}"
        }.getOrElse { "查询失败：${it.javaClass.simpleName}" }
        com.tony.opengbox.core.engine.logger.Logger.i(
            "probe.clipboard[${cmd}]: 宿主剪贴板=${current ?: "空"}；clipboard 服务 $binderInfo",
        )
        finish()
    }

    /**
     * 通知渠道透传验证。
     *
     * 合成一次"guest 的 createNotificationChannel"调用（未知 code，靠 parcel 内容识别），
     * 再按该渠道发一条通知，最后看宿主侧是否重建出 `g:<pkg>:<id>` 渠道。
     */
    private fun runChannelProbe(pkg: String, channelId: String, importance: Int, name: String) {
        val engine = com.tony.opengbox.core.ContainerEngine.get(this)
        runCatching { engine.installFrameworkHooks() }
        val sent = runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val binder = sm.getMethod("getService", String::class.java)
                .invoke(null, "notification") as? android.os.IBinder
                ?: return@runCatching false
            val data = android.os.Parcel.obtain()
            val reply = android.os.Parcel.obtain()
            try {
                data.writeInterfaceToken("android.app.INotificationManager")
                data.writeString(pkg)
                data.writeString(pkg)
                android.app.NotificationChannel(channelId, name, importance).writeToParcel(data, 0)
                data.writeInt(0)
                // 注意：这里刻意不写本应用包名，否则会被"宿主自己的调用"判定放行
                data.writeString(pkg)
                // code 随意：识别是按 parcel 内容做的
                binder.transact(999, data, reply, 0)
                true
            } finally {
                data.recycle()
                reply.recycle()
            }
        }.getOrDefault(false)
        com.tony.opengbox.core.engine.logger.Logger.i("probe.channel: 合成创建调用 sent=$sent")

        val posted = engine.debugPostNotification(pkg, channelId, name)
        com.tony.opengbox.core.engine.logger.Logger.i(
            "probe.channel: 已按渠道发通知 posted=$posted（宿主侧应出现 g:$pkg:$channelId）",
        )
        finish()
    }

    /**
     * 自更新链路验证：真打 `/releases/latest`，把结果打进 engine.log。
     *
     * 发布之后这条才有意义 —— 用来确认"Release 资产名 → 选包规则 → 校验和"确实对得上。
     */
    private fun runUpdateProbe() {
        // probe.update=download 时：按"假装自己是旧版本"走一遍选包 + 下载 + 签名自检
        val wantDownload = intent?.getStringExtra("probe.update") == "download"
        Thread {
            val client = com.tony.opengbox.core.update.GitHubUpdateClient(
                owner = "tonysmith1sme",
                repo = "OpenGBox",
            )
            val debugSigned = com.tony.opengbox.core.update.BuildIdentity
                .isDebugSigned(this, fallback = true)
            com.tony.opengbox.core.engine.logger.Logger.i(
                "probe.update: 本机签名=debugSigned:$debugSigned",
            )

            val localVersion = if (wantDownload) "0.0.1" else
                packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
            val result = runCatching {
                client.check(
                    localVersion = localVersion,
                    abiHint = android.os.Build.SUPPORTED_ABIS.firstOrNull(),
                    preferDebug = debugSigned,
                )
            }
            val check = result.getOrNull()
            com.tony.opengbox.core.engine.logger.Logger.i(
                "probe.update: ${check ?: result.exceptionOrNull()}",
            )

            if (wantDownload && check is com.tony.opengbox.core.update.UpdateCheck.Available) {
                com.tony.opengbox.core.engine.logger.Logger.i(
                    "probe.update: 选中资产=${check.apk.name}（${check.apk.size} 字节）",
                )
                val file = runCatching {
                    kotlinx.coroutines.runBlocking {
                        com.tony.opengbox.core.update.UpdateDownloader(this@ProbeActivity)
                            .download(check.release, check.apk).getOrThrow()
                    }
                }.getOrNull()
                if (file == null) {
                    com.tony.opengbox.core.engine.logger.Logger.i("probe.update: 下载失败")
                } else {
                    val verdict = com.tony.opengbox.core.update.UpdateSignature
                        .check(this, file.absolutePath)
                    com.tony.opengbox.core.engine.logger.Logger.i("probe.update: 签名自检=$verdict")
                    file.delete()
                }
            }
            runOnUiThread { finish() }
        }.start()
    }

    /**
     * 跨应用 provider 探针：直接 `call()` 一个 authority，验证 AM 代理的按需引导是否生效。
     */
    private fun runProviderCallProbe(authority: String) {
        Thread {
            val uri = android.net.Uri.parse("content://$authority")
            val viaCall = runCatching {
                contentResolver.call(uri, "getString", "android_id", null)
            }
            com.tony.opengbox.core.engine.logger.Logger.i(
                "probe.providercall: call() → ${viaCall.getOrNull() ?: viaCall.exceptionOrNull()}",
            )
            val viaQuery = runCatching {
                contentResolver.query(uri, null, null, null, null)?.use { "行数=${it.count}" }
            }
            com.tony.opengbox.core.engine.logger.Logger.i(
                "probe.providercall: query() → ${viaQuery.getOrNull() ?: viaQuery.exceptionOrNull()}",
            )
            val attempted = com.tony.opengbox.core.engine.server.virtualservice
                .CrossAppProviderBootstrap.attemptedAuthorities()
            val known = com.tony.opengbox.core.engine.server.virtualservice
                .GuestProviderRegistry.authorities()
            com.tony.opengbox.core.engine.logger.Logger.i(
                "probe.providercall: 已尝试=$attempted；可应答=$known",
            )
            runOnUiThread { finish() }
        }.start()
    }

    /**
     * PendingIntent 分流验证：从 APK 清单里挑一个 **Service**，按"通知按钮"的形态
     * 调 `dispatchPendingIntent`，应看到"后台启动服务"而不是打开页面。
     */
    private fun runPendingDispatchProbe(pkg: String) {
        val engine = com.tony.opengbox.core.ContainerEngine.get(this)
        val app = engine.registry.find(pkg)
        if (app == null) {
            com.tony.opengbox.core.engine.logger.Logger.i("probe.pidispatch: 容器里没有 $pkg")
            finish()
            return
        }
        val info = packageManager.getPackageArchiveInfo(
            app.apkPath,
            android.content.pm.PackageManager.GET_SERVICES,
        )
        val service = info?.services?.firstOrNull()?.name
        if (service == null) {
            com.tony.opengbox.core.engine.logger.Logger.i("probe.pidispatch: $pkg 的清单里没有 Service")
            finish()
            return
        }
        val fullName = if (service.startsWith(".")) pkg + service else service
        com.tony.opengbox.core.engine.logger.Logger.i("probe.pidispatch: 目标服务 $fullName")
        val handled = engine.dispatchPendingIntent(pkg, null, fullName, this)
        com.tony.opengbox.core.engine.logger.Logger.i(
            "probe.pidispatch: handled=$handled（true 表示已在容器内后台执行，不需要打开页面）",
        )
        finish()
    }

    private fun runGuestLaunch(pkg: String, component: String? = null, data: String? = null) {
        val engine = com.tony.opengbox.core.ContainerEngine.get(this)
        val app = engine.registry.find(pkg)
        if (app == null) {
            com.tony.opengbox.core.engine.logger.Logger.i("probe.launch: 容器里没有 $pkg")
            finish()
            return
        }
        if (!component.isNullOrEmpty()) {
            // 直接构造一次"容器内跳转"：与 AmHook 路由后交给 ProxyActivity 的形态一致
            val intent = Intent(this, com.tony.opengbox.core.engine.proxy.ProxyActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_PACKAGE, pkg)
                putExtra(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_COMPONENT, component)
                // 有 data 时把整条 intent 编码成 URI 走 EXTRA_ORIGINAL_URI 通道，
                // 容器页会用它还原出带 data 的原始 Intent（和 PendingIntent 进来时同一条路）。
                if (!data.isNullOrEmpty()) {
                    val original = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(data))
                        .setClassName(pkg, component)
                    putExtra(
                        com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_ORIGINAL_URI,
                        original.toUri(Intent.URI_INTENT_SCHEME),
                    )
                }
            }
            val r = runCatching { startActivity(intent) }
            com.tony.opengbox.core.engine.logger.Logger.i(
                "probe.launch: $pkg/$component data=$data → $r",
            )
            finish()
            return
        }
        val r = runCatching { engine.runtime.launch(app) }
        com.tony.opengbox.core.engine.logger.Logger.i("probe.launch: ${app.packageName} → $r")
        finish()
    }

}
