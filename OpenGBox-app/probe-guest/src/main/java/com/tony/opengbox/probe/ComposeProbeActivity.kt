package com.tony.opengbox.probe

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 容器能力的**对照实验**：一个纯 Compose 页面。
 *
 * 目的：把"Play Store 的 Compose 不组合"这件事掰成两半——
 * - 如果这个页面在容器里也画不出来 → 是**容器不支持 Compose**，该按真窗口方案重构；
 * - 如果它能正常显示 → 容器没问题，问题在 Play Store 那边（混淆后的 lifecycle 契约）。
 *
 * 故意用 `ComponentActivity` + `setContent`，和 Play Store 的形态一致。
 */
class ComposeProbeActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.i(TAG, "ComposeProbeActivity.onCreate")
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    var clicks by remember { mutableIntStateOf(0) }
                    Column(modifier = Modifier.padding(32.dp)) {
                        Text(text = "Compose 在容器里的对照组", style = MaterialTheme.typography.headlineSmall)
                        Text(text = "如果你看到这行字，说明 Compose 能组合")
                        Button(onClick = { clicks++; Log.i(TAG, "click=$clicks") }) {
                            Text(text = "点我（$clicks）")
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 页面真正画出来以后再报一次尺寸，用来判断"组合成功但没画"
        window.decorView.postDelayed({
            val decor = window.decorView
            val children = (decor as? android.view.ViewGroup)?.childCount ?: -1
            Log.i(TAG, "decor=${decor.width}x${decor.height} child=$children")
        }, 1500)
    }

    companion object {
        private const val TAG = "OpenGBoxComposeProbe"
    }
}
