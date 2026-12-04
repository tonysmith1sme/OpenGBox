package com.tony.opengbox.core.engine.extension.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.tony.opengbox.core.ContainerEngine

/**
 * 宿主悬浮球（`:pushservice` 之外唯一常驻前台的服务）。
 *
 * 用途与验证价值：
 * - **验证 `SYSTEM_ALERT_WINDOW` 通路**：guest 应用的悬浮窗走的是同一权限，
 *   只要这个球能显示，就说明容器进程已经具备悬浮窗能力；
 * - 实际功能：常驻一个小球，点击回到容器首页，长按退出。
 *
 * 悬浮球自身用 API 26+ 的 `TYPE_APPLICATION_OVERLAY`（低版本用 `TYPE_PHONE`）。
 */
class FloatingDockService : Service() {

    private var windowManager: WindowManager? = null
    private var dockView: View? = null
    private var params: WindowManager.LayoutParams? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundCompat()
        showDock()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        runCatching { dockView?.let { windowManager?.removeView(it) } }
        dockView = null
        super.onDestroy()
    }

    private fun showDock() {
        if (!OverlaySupport.status(this).granted) {
            stopSelf()
            return
        }
        val wm = getSystemService(WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm

        val size = (56 * resources.displayMetrics.density).toInt()
        val view = TextView(this).apply {
            text = "G"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xCC3949AB.toInt())
            }
            setOnClickListener {
                val launch = packageManager.getLaunchIntentForPackage(packageName)
                launch?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { launch?.let { startActivity(it) } }
            }
        }

        val lp = WindowManager.LayoutParams(
            size,
            size,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - size - 24
            y = resources.displayMetrics.heightPixels / 2
        }

        // 可拖动
        view.setOnTouchListener(object : View.OnTouchListener {
            private var downX = 0f
            private var downY = 0f
            private var startX = 0
            private var startY = 0
            private var dragging = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        startX = lp.x
                        startY = lp.y
                        dragging = false
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downX
                        val dy = event.rawY - downY
                        if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) dragging = true
                        if (dragging) {
                            lp.x = startX + dx.toInt()
                            lp.y = startY + dy.toInt()
                            runCatching { wm.updateViewLayout(v, lp) }
                        }
                    }

                    MotionEvent.ACTION_UP -> {
                        if (!dragging) v.performClick()
                    }
                }
                return true
            }
        })

        runCatching { wm.addView(view, lp) }
            .onSuccess {
                dockView = view
                params = lp
                android.util.Log.i("OpenGBoxTrace", "floating dock shown")
            }
            .onFailure {
                android.util.Log.i("OpenGBoxTrace", "floating dock failed: ${it.javaClass.simpleName} ${it.message}")
                stopSelf()
            }
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun startForegroundCompat() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm?.createNotificationChannel(
                NotificationChannel(CHANNEL, "容器悬浮球", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        builder.setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("容器悬浮球运行中")
            .setContentText("点击回到 OpenGBox")
        val notification = builder.build()
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, FOREGROUND_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
    }

    companion object {
        private const val CHANNEL = "opengbox_dock"
        private const val NOTIFICATION_ID = 0x0B0B
        private const val FOREGROUND_TYPE_SPECIAL_USE = 0x40000000 // FOREGROUND_SERVICE_TYPE_SPECIAL_USE

        fun start(context: android.content.Context) {
            val intent = Intent(context, FloatingDockService::class.java)
            runCatching { context.startForegroundService(intent) }
                .recoverCatching { context.startService(intent) }
        }

        fun stop(context: android.content.Context) {
            runCatching { context.stopService(Intent(context, FloatingDockService::class.java)) }
        }

        fun isRunning(): Boolean = running

        @Volatile
        var running: Boolean = false
            private set
    }
}
