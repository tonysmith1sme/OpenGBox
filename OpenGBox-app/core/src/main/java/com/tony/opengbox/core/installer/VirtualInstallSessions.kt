package com.tony.opengbox.core.installer

import android.content.*
import android.content.pm.PackageInstaller
import android.os.*
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.reflect.HiddenApi
import java.io.File
import java.lang.reflect.Proxy
import org.json.JSONObject

/** Persistent private staging; no operation delegates to the system installer. */
internal class VirtualInstallSessions(
    private val context: Context,
    private val installerPackage: String,
    private val userId: Int,
    private val instanceId: Int,
) {
    private class Writer(val server: ParcelFileDescriptor, val name: String) {
        var closed = false
        var failed = false
    }
    companion object {
        private data class Callback(
            val value: Any, val root: String, val userId: Int, val installer: String,
            val instanceId: Int, val death: IBinder.DeathRecipient,
        )
        private val callbacks = mutableMapOf<IBinder, Callback>()
        private val callbackThread = HandlerThread("opengbox-installer-callbacks").apply { start() }
        private val callbackHandler = Handler(callbackThread.looper)
        private val gate = Any()
        private val openHandles = mutableMapOf<String, Int>()
        private val committing = mutableSetOf<String>()
        private val writers = mutableMapOf<String, MutableList<Writer>>()
    }
    private fun callback(id: Int, name: String, vararg arguments: Any) {
        val targets = synchronized(gate) {
            callbacks.values.filter {
                it.root == root.absolutePath && it.userId == userId &&
                    (it.installer != installerPackage || it.instanceId == instanceId)
            }
        }
        callbackHandler.post {
            val iface = Class.forName("android.content.pm.IPackageInstallerCallback")
            val method = iface.methods.single { it.name == name }
            for (target in targets) runCatching { method.invoke(target.value, id, *arguments) }
                .onFailure { android.util.Log.w("OpenGBoxInstaller", "Callback $name delivery failed") }
        }
    }
    private fun key(id: Int) = File(root, id.toString()).absolutePath
    private fun isActive(id: Int) = synchronized(gate) {
        (openHandles[key(id)] ?: 0) > 0 || key(id) in committing
    }
    private fun changeActive(id: Int, action: () -> Unit) = synchronized(gate) {
        val before = isActive(id)
        action()
        val after = isActive(id)
        if (before != after) callback(id, "onSessionActiveChanged", after)
    }
    private fun <T> mutate(id: Int, block: () -> T): T = synchronized(gate) {
        InstallSessionLock.take(dir(id)).use { block() }
    }

    private fun progress(id: Int, value: Float, add: Boolean = false) = mutate(id) {
        requireOpen(id)
        require(value.isFinite()) { "Invalid progress" }
        val meta = metadata(id)
        val client = ((if (add) meta.optDouble("clientProgress", 0.0).toFloat() else 0f) + value).coerceIn(0f, 1f)
        val total = client * 0.8f
        save(id, meta.put("clientProgress", client).put("progress", total))
        callback(id, "onSessionProgressChanged", total)
    }
    private fun removeSplit(id: Int, name: String) = mutate(id) {
        requireOpen(id)
        SessionApkSet.requireName(name)
        val meta = metadata(id)
        require(meta.optInt("mode") == PackageInstaller.SessionParams.MODE_INHERIT_EXISTING) {
            "Removing splits requires an inherit session"
        }
        val names = meta.optJSONArray("removedSplits") ?: org.json.JSONArray()
        if ((0 until names.length()).none { names.getString(it) == name }) names.put(name)
        save(id, meta.put("removedSplits", names))
    }

    private fun requireOwner(id: Int) {
        val meta = metadata(id)
        check(meta.optInt("userId", 0) == userId &&
            meta.optInt("installerInstance", 1) == instanceId &&
            meta.optString("installer", context.packageName) == installerPackage) { "Session belongs to another installer" }
    }
    private fun requireOpen(id: Int) {
        requireOwner(id)
        check(metadata(id).optString("state") == "open") { "Session is sealed" }
    }
    private fun save(id: Int, meta: JSONObject) {
        val atomic = android.util.AtomicFile(File(dir(id), "session.json"))
        val output = atomic.startWrite()
        try {
            output.write(meta.put("updatedAt", System.currentTimeMillis()).toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (failure: Exception) {
            atomic.failWrite(output)
            throw failure
        }
    }
    private fun abandon(id: Int) = mutate(id) {
        requireOwner(id)
        recoverInterrupted(id, metadata(id))
        check(metadata(id).optString("state") != "sealed") { "Session is committing" }
        writers.remove(key(id)).orEmpty().forEach { runCatching { it.server.close() } }
        changeActive(id) { openHandles.remove(key(id)); committing.remove(key(id)) }
        val wasOpen = metadata(id).optString("state") == "open"
        dir(id).deleteRecursively()
        if (wasOpen) callback(id, "onSessionFinished", false)
    }
    private val root = File(context.filesDir, "container/install-sessions").apply { mkdirs() }
    /** Durable high-water mark; the OS lock coordinates allocation across processes. */
    private fun allocateId(): Int = synchronized(gate) {
        java.io.RandomAccessFile(File(root, "allocation.lock"), "rw").use { lockFile ->
            lockFile.channel.lock().use {
                val counter = android.util.AtomicFile(File(root, "last-session-id"))
                val persisted = if (counter.baseFile.exists() || File(root, "last-session-id.bak").exists()) {
                    counter.openRead().bufferedReader().use { it.readText().toInt() }
                } else 0
                val existing = root.listFiles().orEmpty().mapNotNull { it.name.toIntOrNull() }.maxOrNull() ?: 0
                val next = Math.addExact(maxOf(persisted, existing), 1)
                check(next > 0) { "Session IDs exhausted" }
                val output = counter.startWrite()
                try {
                    output.write(next.toString().toByteArray(Charsets.UTF_8))
                    counter.finishWrite(output)
                } catch (failure: Exception) {
                    counter.failWrite(output)
                    throw failure
                }
                next
            }
        }
    }
    private fun dir(id: Int) = File(root, id.toString()).also { check(it.isDirectory) { "Unknown session $id" } }
    private fun metadata(id: Int): JSONObject {
        val file = File(dir(id), "session.json")
        // AtomicFile.openRead can delete another process's pending .new file.
        val input = if (file.isFile) file.inputStream() else android.util.AtomicFile(file).openRead()
        return input.bufferedReader().use { JSONObject(it.readText()) }
    }

    private fun discardPayload(id: Int) {
        dir(id).listFiles().orEmpty().filter { it.isFile && !SessionFileNames.isInternal(it.name) }
            .forEach { it.delete() }
    }

    /**
     * Reconcile a sealed session only when the owner no longer has the OS lock.
     * A recorded registration generation allows recovery after the registry
     * rename, without ever replaying an install or a lost IntentSender.
     */
    private fun recoverInterrupted(id: Int, observed: JSONObject): JSONObject = synchronized(gate) {
        if (observed.optString("state") != "sealed" || key(id) in committing ||
            observed.optString("installer", context.packageName) != installerPackage ||
            observed.optInt("installerInstance", 1) != instanceId ||
            observed.optInt("userId", 0) != userId) return observed
        val lock = InstallSessionLock.tryTake(dir(id)) ?: return observed
        lock.use {
            val meta = metadata(id)
            if (meta.optString("state") != "sealed") return meta
            val stamp = meta.optLong("targetStamp", 0L)
            val installed = if (stamp > 0) {
                val paths = com.tony.opengbox.core.storage.ContainerPaths(context)
                com.tony.opengbox.core.storage.AppRegistry(paths.registryFile(userId))
                    .find(meta.getString("package"), meta.getInt("targetInstance"))?.installedAt == stamp
            } else false
            val legacy = if (installed) 1 else -115
            meta.put("state", if (installed) "installed" else "failed")
                .put("status", InstallStatus.publicStatus(legacy)).put("legacyStatus", legacy)
                .put("message", if (installed) "Installed in container" else "Commit interrupted")
            if (installed) meta.put("progress", 1f)
            save(id, meta)
            discardPayload(id)
            callback(id, "onSessionFinished", installed)
            meta
        }
    }
    private fun info(id: Int): PackageInstaller.SessionInfo {
        val result = PackageInstaller.SessionInfo::class.java.getDeclaredConstructor().newInstance()
        val meta = recoverInterrupted(id, metadata(id))
        check(meta.optInt("userId", 0) == userId) { "Session belongs to another user" }
        val installer = meta.optString("installer", context.packageName)
        check(installer != installerPackage || meta.optInt("installerInstance", 1) == instanceId)
        check(meta.optString("state") in setOf("open", "sealed")) { "Session finished" }
        HiddenApi.setInstanceObject(result, "appPackageName", meta.optString("package").takeIf { it.isNotBlank() })
        HiddenApi.setInstanceObject(result, "installerPackageName", installer)
        fun field(name: String, value: Any) {
            runCatching { result.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(result, value) }
        }
        field("mode", meta.optInt("mode", PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        field("sizeBytes", meta.optLong("sizeBytes", -1L))
        field("createdMillis", meta.optLong("createdAt", 0L))
        field("updatedMillis", meta.optLong("updatedAt", 0L))
        result.javaClass.getDeclaredField("sealed").apply { isAccessible = true }
            .setBoolean(result, meta.optString("state") != "open")
        result.javaClass.getDeclaredField("active").apply { isAccessible = true }.setBoolean(result, isActive(id) || meta.optString("state") == "sealed")
        result.javaClass.getDeclaredField("progress").apply { isAccessible = true }
            .setFloat(result, meta.optDouble("progress", 0.0).toFloat())
        result.javaClass.getDeclaredField("sessionId").apply { isAccessible = true }.setInt(result, id)
        return result
    }
    fun proxy(iface: Class<*>): Any = Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, args ->
        val values = args.orEmpty()
        when (method.name) {
            "createSession" -> synchronized(gate) {
                val params = values.filterIsInstance<PackageInstaller.SessionParams>().first()
                val id = allocateId()
                check(File(root, "$id").mkdir()) { "Cannot create session directory" }
                fun parameter(name: String): Number? = runCatching {
                    params.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(params) as? Number
                }.getOrNull()
                val meta = JSONObject().put("package", HiddenApi.getInstanceObject(params, "appPackageName"))
                    .put("state", "open").put("userId", userId).put("installer", installerPackage)
                    .put("installerInstance", instanceId).put("createdAt", System.currentTimeMillis())
                    .put("mode", parameter("mode")?.toInt() ?: PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    .put("sizeBytes", parameter("sizeBytes")?.toLong() ?: -1L)
                save(id, meta)
                callback(id, "onSessionCreated")
                id
            }
            "openSession" -> session(values[0] as Int)
            "getSessionInfo" -> runCatching { info(values[0] as Int) }.getOrNull()
            "getMySessions", "getAllSessions" -> {
                val list = root.listFiles().orEmpty().mapNotNull { it.name.toIntOrNull() }.mapNotNull { id ->
                    runCatching {
                        if (method.name == "getMySessions") requireOwner(id)
                        info(id)
                    }.getOrNull()
                }
                Class.forName("android.content.pm.ParceledListSlice").getConstructor(List::class.java).newInstance(list)
            }
            "getStagedSessions" -> Class.forName("android.content.pm.ParceledListSlice")
                .getConstructor(List::class.java).newInstance(emptyList<Any>())
            "abandonSession" -> { abandon(values[0] as Int); null }
            "registerCallback" -> synchronized(gate) {
                val value = values.first { it is IInterface } as IInterface
                val binder = value.asBinder()
                if (!callbacks.containsKey(binder)) {
                    val death = IBinder.DeathRecipient { synchronized(gate) { callbacks.remove(binder) } }
                    binder.linkToDeath(death, 0)
                    callbacks[binder] = Callback(value, root.absolutePath, userId, installerPackage, instanceId, death)
                }
                null
            }
            "unregisterCallback" -> synchronized(gate) {
                val value = values.first { it is IInterface } as IInterface
                callbacks.remove(value.asBinder())?.let { value.asBinder().unlinkToDeath(it.death, 0) }
                null
            }
            "updateSessionAppIcon", "updateSessionAppLabel" -> null
            "toString" -> "VirtualInstallSessions"
            "asBinder" -> Binder()
            else -> throw UnsupportedOperationException("Virtual installer method: ${method.name}")
        }
    }
    private fun session(id: Int): Any {
        mutate(id) {
            requireOpen(id)
            changeActive(id) { openHandles[key(id)] = (openHandles[key(id)] ?: 0) + 1 }
        }
        var closed = false
        fun closeHandle() = synchronized(gate) {
            if (!closed) {
                closed = true
                changeActive(id) {
                    val remaining = (openHandles[key(id)] ?: 0) - 1
                    if (remaining <= 0) openHandles.remove(key(id)) else openHandles[key(id)] = remaining
                }
            }
        }
        val iface = Class.forName("android.content.pm.IPackageInstallerSession")
        val transport = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code == INTERFACE_TRANSACTION) {
                    reply?.writeString("android.content.pm.IPackageInstallerSession")
                    return true
                }
                data.enforceInterface("android.content.pm.IPackageInstallerSession")
                val response = reply ?: return false
                when (code) {
                    1, 2 -> { progress(id, data.readFloat(), code == 2); response.writeNoException() }
                    3 -> {
                        response.writeNoException()
                        response.writeStringArray(dir(id).listFiles().orEmpty().filter { !SessionFileNames.isInternal(it.name) }.map { it.name }.toTypedArray())
                    }
                    4, 5 -> {
                        val name = requireNotNull(data.readString())
                        SessionFileNames.requirePayload(name)
                        val file = File(dir(id), name)
                        val fd = if (code == 4) {
                            val offset = data.readLong()
                            data.readLong()
                            require(offset >= 0)
                            openWriteBridge(id, file, offset)
                        } else ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                        response.writeNoException()
                        response.writeTypedObject(fd, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
                    }
                    7 -> {
                        val name = requireNotNull(data.readString())
                        require(data.dataAvail() == 0)
                        removeSplit(id, name)
                        response.writeNoException()
                    }
                    8 -> { closeHandle(); response.writeNoException() }
                    10 -> { abandon(id); response.writeNoException() }
                    17 -> { response.writeNoException(); response.writeTypedObject<Parcelable>(null, 0) }
                    else -> return super.onTransact(code, data, reply, flags)
                }
                return true
            }
        }
        return Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, args ->
            val values = args.orEmpty()
            fun target(): File {
                val name = values[0] as String
                SessionFileNames.requirePayload(name)
                return File(dir(id), name)
            }
            when (method.name) {
                "openWrite" -> {
                    val file = target()
                    val offset = values[1] as Long
                    require(offset >= 0)
                    openWriteBridge(id, file, offset)
                }
                "removeSplit" -> { removeSplit(id, values[0] as String); null }
                "openRead" -> ParcelFileDescriptor.open(target(), ParcelFileDescriptor.MODE_READ_ONLY)
                "openWriteAppMetadata" -> openWriteBridge(id, File(dir(id), "app.metadata"), 0)
                "removeAppMetadata" -> mutate(id) { requireOpen(id); File(dir(id), "app.metadata").delete(); null }
                "setChecksums" -> null // Checksums are not implemented; do not claim signature verification.
                "getNames" -> dir(id).listFiles().orEmpty().filter { !SessionFileNames.isInternal(it.name) }.map { it.name }.toTypedArray()
                "commit" -> { commit(id, values.filterIsInstance<IntentSender>().first()); null }
                "abandon" -> { abandon(id); null }
                "setClientProgress", "addClientProgress" -> {
                    progress(id, values[0] as Float, method.name == "addClientProgress"); null
                }
                "close" -> { closeHandle(); null }
                "isMultiPackage", "isStaged" -> false
                "getParentSessionId" -> -1
                "getChildSessionIds" -> intArrayOf()
                "getDataLoaderParams" -> null
                "asBinder" -> transport
                else -> throw UnsupportedOperationException("Virtual session method: ${method.name}")
            }
        }
    }
    /** Public Session streams speak FileBridge's big-endian command protocol. */
    private fun openWriteBridge(id: Int, file: File, offset: Long): ParcelFileDescriptor = synchronized(gate) {
        val lease = InstallSessionLock.take(dir(id))
        val pair = try {
            requireOpen(id)
            val active = writers.getOrPut(key(id)) { mutableListOf() }
            check(active.none { it.name == file.name && !it.failed && !it.closed }) { "Payload already open" }
            val meta = metadata(id)
            val incomplete = meta.optJSONObject("incomplete") ?: JSONObject()
            check(offset == 0L || !incomplete.has(file.name)) { "Interrupted payload must be rewritten" }
            save(id, meta.put("incomplete", incomplete.put(file.name, true)))
            active.removeAll { it.name == file.name && (it.failed || it.closed) }
            ParcelFileDescriptor.createSocketPair()
        } catch (t: Throwable) {
            lease.close()
            throw t
        }
        val writer = Writer(pair[0], file.name)
        writers.getValue(key(id)).add(writer)
        val thread = Thread({
            val server = pair[0]
            try {
                java.io.RandomAccessFile(file, "rw").use { target ->
                    if (offset == 0L) target.setLength(0)
                    target.seek(offset)
                    val input = java.io.DataInputStream(java.io.FileInputStream(server.fileDescriptor))
                    val output = java.io.DataOutputStream(java.io.FileOutputStream(server.fileDescriptor))
                    val buffer = ByteArray(65536)
                    while (true) {
                        val command = input.readInt()
                        val length = input.readInt()
                        when (command) {
                            1 -> {
                                require(length >= 0)
                                var remaining = length
                                while (remaining > 0) {
                                    val count = input.read(buffer, 0, minOf(buffer.size, remaining))
                                    check(count > 0) { "Truncated session write" }
                                    target.write(buffer, 0, count)
                                    remaining -= count
                                }
                            }
                            2, 3 -> {
                                target.fd.sync()
                                if (command == 3) {
                                    target.close()
                                    synchronized(gate) {
                                        requireOpen(id)
                                        val meta = metadata(id)
                                        meta.optJSONObject("incomplete")?.remove(file.name)
                                        save(id, meta)
                                        writer.closed = true
                                        lease.close()
                                    }
                                }
                                // Framework FileBridge reads the eight-byte ACK
                                // in one read; don't expose a four-byte prefix.
                                val ack = java.nio.ByteBuffer.allocate(8)
                                    .putInt(command).putInt(0).array()
                                output.write(ack)
                                output.flush()
                                if (command == 3) break
                            }
                            else -> error("Unknown FileBridge command $command")
                        }
                    }
                }
            } catch (e: Exception) {
                synchronized(gate) { if (!writer.closed) writer.failed = true }
                android.util.Log.w("OpenGBoxInstaller", "Session write bridge failed: ${e.javaClass.simpleName}")
            } finally {
                runCatching { server.close() }
                lease.close()
            }
        }, "opengbox-session-write")
        try {
            thread.start()
        } catch (t: Throwable) {
            writer.failed = true
            pair.forEach { runCatching { it.close() } }
            lease.close()
            throw t
        }
        pair[1]
    }
    private fun commit(id: Int, sender: IntentSender) {
        val lease = synchronized(gate) {
            val lock = InstallSessionLock.take(dir(id))
            try {
                requireOpen(id)
                val active = writers[key(id)].orEmpty()
                check(active.none { it.failed }) { "Session write failed" }
                check(active.all { it.closed }) { "Files still open" }
                val meta = metadata(id)
                check((meta.optJSONObject("incomplete")?.length() ?: 0) == 0) { "Interrupted session write" }
                save(id, meta.put("state", "sealed").put("clientProgress", 1f).put("progress", 0.8f))
                changeActive(id) { committing.add(key(id)) }
                callback(id, "onSessionProgressChanged", 0.8f)
                lock
            } catch (t: Throwable) {
                lock.close()
                throw t
            }
        }
        var released = false
        fun release() = synchronized(gate) {
            if (released) return@synchronized
            released = true
            writers.remove(key(id))
            changeActive(id) { committing.remove(key(id)); openHandles.remove(key(id)) }
            lease.close()
        }
        try {
            Thread({
                try {
                    completeCommit(id, sender, ::release)
                } catch (e: Exception) {
                    android.util.Log.w("OpenGBoxInstaller", "Session $id interrupted: ${e.javaClass.simpleName}")
                } finally {
                    release()
                }
            }, "opengbox-install-$id").start()
        } catch (t: Throwable) {
            release()
            throw t
        }
    }

    private fun completeCommit(id: Int, sender: IntentSender, release: () -> Unit) {
        val outcome = runCatching {
            val stage = dir(id)
            val meta = metadata(id)
            val mode = meta.getInt("mode")
            require(mode == PackageInstaller.SessionParams.MODE_FULL_INSTALL ||
                mode == PackageInstaller.SessionParams.MODE_INHERIT_EXISTING) { "Unsupported install mode" }
            val removed = meta.optJSONArray("removedSplits")?.let { names ->
                (0 until names.length()).map { names.getString(it) }.toSet()
            }.orEmpty()
            val files = stage.listFiles().orEmpty().filter { file ->
                file.isFile && !SessionFileNames.isInternal(file.name) && file.name != "app.metadata" &&
                    file.extension !in setOf("dm", "idsig")
            }.sortedBy { it.name }
            kotlinx.coroutines.runBlocking {
                ContainerEngine.get(context).installer.installPayload(
                    files, meta.optString("package"), installerPackage, userId, instanceId,
                    mode == PackageInstaller.SessionParams.MODE_INHERIT_EXISTING, removed,
                ) { app ->
                    save(id, metadata(id).put("package", app.packageName)
                        .put("targetInstance", app.instanceId).put("targetStamp", app.installedAt))
                }
            }
        }.getOrElse { InstallOutcome.Failure(it.message ?: "Invalid session", if (it is IllegalArgumentException) -2 else -110) }
        val success = outcome is InstallOutcome.Success
        val legacyStatus = if (success) 1 else (outcome as InstallOutcome.Failure).legacyStatus
        val publicStatus = InstallStatus.publicStatus(legacyStatus)
        val result = Intent().putExtra(PackageInstaller.EXTRA_SESSION_ID, id)
            .putExtra(PackageInstaller.EXTRA_STATUS, publicStatus)
            .putExtra("android.content.pm.extra.LEGACY_STATUS", legacyStatus)
            .putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, if (success) "Installed in container" else (outcome as InstallOutcome.Failure).reason)
        val packageName = (outcome as? InstallOutcome.Success)?.app?.packageName
            ?: metadata(id).optString("package").takeIf { it.isNotBlank() }
        if (packageName != null) result.putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, packageName)
        val meta = metadata(id).put("state", if (success) "installed" else "failed")
            .put("package", packageName)
            .put("progress", if (success) 1f else 0.8f)
            .put("legacyStatus", legacyStatus)
            .put("status", result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE))
            .put("message", result.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        synchronized(gate) {
            save(id, meta)
            discardPayload(id)
            release()
        }
        if (success) callback(id, "onSessionProgressChanged", 1f)
        callback(id, "onSessionFinished", success)
        runCatching { sender.sendIntent(context, 0, result, null, null) }
            .onFailure { android.util.Log.w("OpenGBoxInstaller", "Session $id result delivery failed: ${it.javaClass.simpleName}") }
    }
}
