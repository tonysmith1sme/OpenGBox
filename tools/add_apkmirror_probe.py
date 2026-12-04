import io

p = r'E:\OpenGBox\OpenGBox-app\app\src\main\java\com\tony\opengbox\ProbeActivity.kt'
s = io.open(p, encoding='utf-8').read()

old = '''        if (intent?.getStringExtra("probe.listAccounts") != null) {
            runListAccounts()
            return
        }'''
new = '''        if (intent?.getStringExtra("probe.listAccounts") != null) {
            runListAccounts()
            return
        }
        // APKMirror 可抓性验证：普通 HTTP 一律 403（Cloudflare），这里试 WebView
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.apkmirror 1
        if (intent?.getStringExtra("probe.apkmirror") != null) {
            runApkMirrorProbe()
            return
        }'''
assert old in s
s = s.replace(old, new, 1)

anchor = '''    /** 把指定 APK 导入容器（供 device_verify / 手工 adb 触发）。 */'''
impl = '''    /**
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
                            "return h.length+'|'+h.indexOf('google-play-store')+'|'+h.indexOf('Cloudflare');})()",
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

''' + anchor
assert anchor in s
s = s.replace(anchor, impl, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('apkmirror WebView probe added')
