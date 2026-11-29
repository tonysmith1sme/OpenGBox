package com.tony.opengbox

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.ui.OpenGBoxApp
import com.tony.opengbox.ui.theme.OpenGBoxTheme

class MainActivity : ComponentActivity() {

    private var incomingApk by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        incomingApk = apkUriFrom(intent)

        val engine = ContainerEngine.get(this)
        val version = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "0.1.0"

        setContent {
            var themeMode by remember { mutableStateOf(engine.settings.themeMode) }

            OpenGBoxTheme(themeMode = themeMode) {
                OpenGBoxApp(
                    themeMode = themeMode,
                    appVersion = version,
                    pendingApk = incomingApk,
                    onPendingApkConsumed = { incomingApk = null },
                    onThemeModeChange = { mode ->
                        themeMode = mode
                        engine.settings.themeMode = mode
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingApk = apkUriFrom(intent)
    }

    /** 支持从文件管理器"用 OpenGBox 打开"APK。 */
    private fun apkUriFrom(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val mime = intent.type.orEmpty()
        if (mime != "application/vnd.android.package-archive") return null
        return intent.data
    }
}
