package com.tony.opengbox

import com.tony.opengbox.core.ContainerEngine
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
    try {
        test(copy)
    } finally {
        val current = engine.registry.find(pkg, instance)
        if (current == copy || (allowSelfUpdate && current?.copy(installedAt = copy.installedAt) == copy)) {
            check(runBlocking { engine.installer.uninstall(pkg, instance, copy.userId) })
            check(engine.processSlots.indexOf(copy.processKey) == null)
            check(!engine.paths.dataDir(copy.userId, pkg, instance).exists())
        }
    }
}
