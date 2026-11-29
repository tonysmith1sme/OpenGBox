package com.tony.opengbox

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.storage.AppSettings
import com.tony.opengbox.ui.OpenGBoxApp
import com.tony.opengbox.ui.theme.OpenGBoxTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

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
                    onThemeModeChange = { mode ->
                        themeMode = mode
                        engine.settings.themeMode = mode
                    },
                )
            }
        }
    }
}
