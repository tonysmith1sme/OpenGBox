package com.tony.opengbox.core.engine.systemservice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import com.tony.opengbox.core.engine.logger.Logger

/** The started lifetime is just the handoff. Active broker bindings are independent. */
internal object PendingServiceDelivery {
    private const val CHANNEL = "opengbox.pending.service"

    fun start(service: Service, intent: Intent, startId: Int) {
        val foreground = intent.getIntExtra(PendingIntentRoute.KEY_KIND, 0) == PendingIntentRoute.FOREGROUND_SERVICE
        try {
            if (foreground) {
                val manager = service.getSystemService(NotificationManager::class.java)
                manager.createNotificationChannel(NotificationChannel(
                    CHANNEL, "容器服务启动", NotificationManager.IMPORTANCE_LOW,
                ))
                val notification = Notification.Builder(service, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_notify_sync)
                    .setContentTitle("OpenGBox 正在启动容器服务")
                    .setOngoing(true)
                    .build()
                service.startForeground(0x6f470000 + intent.getIntExtra(PendingIntentRoute.KEY_SLOT, 0), notification)
            }
            val delivery = PendingIntentProxy.decode(service, intent, service.javaClass)
            if (delivery.engine.services.startPending(delivery) == null) Logger.i("Pending service not resolved")
        } catch (failure: Exception) {
            Logger.i("Pending service rejected: ${failure.javaClass.simpleName}")
        } finally {
            if (foreground) service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
            service.stopSelfResult(startId)
        }
    }
}
