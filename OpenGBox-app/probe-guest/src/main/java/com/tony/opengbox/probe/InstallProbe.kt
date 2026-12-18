package com.tony.opengbox.probe

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Bundle
import android.os.ResultReceiver
import java.io.File

/** Used only by the test APK. The fixture re-installs its own current APK
 * through the guest-facing public API, or submits a deliberately invalid file. */
internal fun startInstallProbe(context: Context, reply: ResultReceiver, valid: Boolean) {
    Thread({
        try {
            val pkg = context.packageName
            check(pkg == "com.tony.opengbox.probe")
            check(context.packageManager.javaClass.simpleName == "GuestPackageManager")
            val source = File(context.packageCodePath)
            val installer = context.packageManager.packageInstaller
            val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(pkg)
                setSize(if (valid) source.length() else 4L)
            })
            reply.send(3, Bundle().apply { putInt("session", id) })
            val flags = PendingIntent.FLAG_ONE_SHOT or
                if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(context, id,
                Intent(context, InstallStatusReceiver::class.java)
                    .setAction("fixture.INSTALL_STATUS").putExtra("reply", reply), flags)
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, -1).use { sink ->
                    if (valid) source.inputStream().use { it.copyTo(sink) } else sink.write(byteArrayOf(1, 2, 3, 4))
                    session.fsync(sink)
                }
                session.commit(pending.intentSender)
            }
        } catch (failure: Throwable) {
            reply.send(-1, Bundle().apply { putString("error", failure.javaClass.name) })
        }
    }, "fixture-install").start()
}

class InstallStatusReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        val reply = intent.getParcelableExtra<ResultReceiver>("reply") ?: return
        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        reply.send(4, Bundle().apply {
            putInt("session", id)
            putInt("status", intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1))
            putInt("legacy", intent.getIntExtra("android.content.pm.extra.LEGACY_STATUS", 0))
            putString("package", intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME))
            putBoolean("message", !intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).isNullOrEmpty())
            putBoolean("active", context.packageManager.packageInstaller.mySessions.any { it.sessionId == id })
        })
    }
}
