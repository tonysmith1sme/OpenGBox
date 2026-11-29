package com.tony.opengbox.probe

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.IntegrityTokenRequest

/**
 * Guest 侧探针：只做一件事——发起一次 Play Integrity 请求。
 *
 * 在容器里运行时，Play Core 内部会用我们传入的 Context 去 `bindService`，
 * 从而被 `GuestContext` 的 tracer 记录（`OpenGBoxTrace`），用于还原 `IGmsServiceBroker.getService` 的 parcel 结构。
 */
class ProbeGuestActivity : Activity() {

    private lateinit var output: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        output = TextView(this).apply {
            textSize = 12f
            setPadding(48, 96, 48, 48)
        }
        setContentView(ScrollView(this).apply {
            addView(LinearLayout(this@ProbeGuestActivity).apply { addView(output) })
        })

        log("ProbeGuest start, pkg=$packageName")
        requestIntegrity()
    }

    private fun requestIntegrity() {
        runCatching {
            val manager = IntegrityManagerFactory.create(applicationContext)
            val request = IntegrityTokenRequest.builder()
                .setNonce("opengbox-probe-" + System.currentTimeMillis())
                .setCloudProjectNumber(0L)
                .build()

            log("requestIntegrityToken() → 调用中")
            manager.requestIntegrityToken(request)
                .addOnSuccessListener { response ->
                    log("✓ token 成功：${response.token().take(60)}…")
                    Log.i(TAG, "SUCCESS token=${response.token().take(120)}")
                }
                .addOnFailureListener { e ->
                    log("✗ 失败：${e.javaClass.simpleName}: ${e.message}")
                    Log.w(TAG, "FAILURE", e)
                }
        }.onFailure {
            log("✗ 调用异常：${it.javaClass.simpleName}: ${it.message}")
            Log.w(TAG, "EXCEPTION", it)
        }
    }

    private fun log(text: String) {
        Log.i(TAG, text)
        output.append(text + "\n")
    }

    companion object {
        private const val TAG = "OpenGBoxProbeGuest"
    }
}
