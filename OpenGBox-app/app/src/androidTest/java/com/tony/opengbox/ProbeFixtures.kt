package com.tony.opengbox

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.servicehook.CrossProcClient
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.installer.InstallOutcome
import kotlinx.coroutines.runBlocking

/** Only remove a temporary copy created by this call. Never reuse existing data. */
internal fun withProbeCopy(
    engine: ContainerEngine, original: InstalledApp, allowSelfUpdate: Boolean = false,
    test: (InstalledApp) -> Unit,
) {
    val pkg = original.packageName
    require(pkg == "com.tony.opengbox.probe")
    val instance = engine.registry.allocateInstanceId(pkg)
    check(!engine.paths.appDir(original.userId, pkg, instance).exists())
    check(!engine.paths.dataDir(original.userId, pkg, instance).exists())
    val outcome = runBlocking { engine.installer.createInstance(original, original.userId) }
    val copy = (outcome as InstallOutcome.Success).app
    check(copy.instanceId == instance && instance != original.instanceId)
    // Closeable.use preserves a test failure even if the slot cannot
    // finish retiring the disposable installation during cleanup.
    java.io.Closeable {
        val current = engine.registry.find(pkg, instance)
        if (current == copy || (allowSelfUpdate && current?.copy(installedAt = copy.installedAt) == copy)) {
            check(runBlocking { engine.installer.uninstall(pkg, instance, copy.userId) }) {
                "Failed to retire temporary ${copy.processKey}"
            }
            check(engine.processSlots.indexOf(copy.processKey) == null)
            check(!engine.paths.dataDir(copy.userId, pkg, instance).exists())
        }
    }.use { test(copy) }
}

/** Hold the real onBind of one disposable instance, with a bounded cleanup
 * path even if the test branch fails. There is no timing-only success case. */
internal fun withBlockedProbeBind(context: Context, test: () -> Unit) {
    val engine = ContainerEngine.get(context)
    val pkg = "com.tony.opengbox.probe"
    val client = CrossProcClient.of(context.applicationContext)
    withProbeCopy(engine, requireNotNull(engine.registry.find(pkg))) { copy ->
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val connected = CountDownLatch(1)
        val expired = AtomicBoolean()
        val gate = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code != FIRST_CALL_TRANSACTION || reply == null) return super.onTransact(code, data, reply, flags)
                waiting.countDown()
                if (!release.await(12, TimeUnit.SECONDS)) expired.set(true)
                reply.writeNoException()
                return true
            }
        }
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) { connected.countDown() }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val slow = Intent("fixture.delayed").setClassName(pkg, "$pkg.BindingGuestService")
            .putExtras(Bundle().apply { putBinder("test-gate", gate) })
        try {
            check(client.bind(slow, conn, pkg, pkg, copy.instanceId))
            check(waiting.await(10, TimeUnit.SECONDS)) { "Deferred bind was not entered" }
            test()
            check(connected.count == 1L && !expired.get()) { "Independent operation waited behind delayed onBind" }
            release.countDown()
            check(connected.await(6, TimeUnit.SECONDS))
            check(client.unbind(conn))
        } finally {
            release.countDown()
            client.unbind(conn)
        }
    }
}
