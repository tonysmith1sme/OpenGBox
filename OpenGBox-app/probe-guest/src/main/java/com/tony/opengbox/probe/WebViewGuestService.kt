package com.tony.opengbox.probe

import android.app.Service
import android.content.Intent
import android.os.*
import android.webkit.WebView
import android.webkit.WebViewClient

/** Loads only a fixed inline page. The fixture has no INTERNET permission. */
open class WebViewGuestService : Service() {
    private var web: WebView? = null

    @Suppress("DEPRECATION")
    override fun onBind(intent: Intent): IBinder {
        val reply = requireNotNull(intent.getParcelableExtra<ResultReceiver>("reply"))
        val marker = requireNotNull(intent.getStringExtra("marker"))
        check(marker.matches(Regex("[a-f0-9]{32}")))
        check(applicationContext.filesDir.parentFile!!.name.startsWith("com.tony.opengbox.probe#"))
        val restart = intent.getBooleanExtra("restart", false)
        if (restart) {
            check(this is RemoteWebViewGuestService)
            check(java.io.File(applicationContext.filesDir, "restart-web-$marker").delete())
        }
        Handler(mainLooper).post {
            try {
                val view = web ?: WebView(applicationContext).also {
                    it.settings.blockNetworkLoads = true
                    it.settings.allowFileAccess = false
                    it.settings.allowContentAccess = false
                    it.settings.domStorageEnabled = true
                    it.settings.javaScriptEnabled = true
                    web = it
                }
                view.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String?) {
                        if (url != ORIGIN) return
                        view.evaluateJavascript("""
                            (function() {
                              var old = localStorage.getItem('probe') || 'empty';
                              localStorage.setItem('probe', '$marker');
                              return old + '/' + localStorage.getItem('probe') + '/' +
                                  document.getElementById('status').textContent;
                            })()
                        """.trimIndent()) { result ->
                            reply.send(0, Bundle().apply {
                                putString("value", result)
                                if (restart) putBinder("lifetime", Binder())
                                putInt("pid", Process.myPid())
                                putString("directory", applicationContext.dataDir.absolutePath)
                                if (Build.VERSION.SDK_INT >= 28) putString("process", android.app.Application.getProcessName())
                            })
                            if (restart) {
                                // Let Chromium persist DOM storage before this test process exits.
                                Handler(mainLooper).postDelayed({ kotlin.system.exitProcess(0) }, 3000)
                            }
                        }
                    }
                }
                view.loadDataWithBaseURL(ORIGIN, "<html><body><p id='status'>ready</p></body></html>",
                    "text/html", "UTF-8", null)
            } catch (failure: Throwable) {
                reply.send(-1, Bundle().apply {
                    putString("error", generateSequence(failure) { it.cause }.take(6)
                        .joinToString(" / ") {
                            when {
                                it.message?.contains("same data directory", ignoreCase = true) == true -> "shared WebView data directory"
                                it.message?.contains("lock", ignoreCase = true) == true -> "directory lock"
                                else -> it.javaClass.simpleName
                            }
                        })
                })
            }
        }
        return Binder()
    }

    override fun onDestroy() {
        web?.destroy()
        web = null
        super.onDestroy()
    }

    private companion object { const val ORIGIN = "https://opengbox-probe.invalid/" }
}

class RemoteWebViewGuestService : WebViewGuestService()
