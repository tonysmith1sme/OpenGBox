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
internal class VirtualInstallSessions(private val context: Context) {
    private val root = File(context.filesDir, "container/install-sessions").apply { mkdirs() }
    private fun dir(id: Int) = File(root, id.toString()).also { check(it.isDirectory) { "Unknown session $id" } }
    private fun metadata(id: Int) = android.util.AtomicFile(File(dir(id), "session.json"))
        .openRead().bufferedReader().use { JSONObject(it.readText()) }
    private fun info(id: Int): PackageInstaller.SessionInfo {
        val result = PackageInstaller.SessionInfo::class.java.getDeclaredConstructor().newInstance()
        HiddenApi.setInstanceObject(result, "appPackageName", metadata(id).optString("package"))
        result.javaClass.getDeclaredField("sessionId").apply { isAccessible = true }.setInt(result, id)
        return result
    }
    fun proxy(iface: Class<*>): Any = Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, args ->
        val values = args.orEmpty()
        when (method.name) {
            "createSession" -> synchronized(VirtualInstallSessions::class.java) {
                val params = values.filterIsInstance<PackageInstaller.SessionParams>().first()
                val id = (root.listFiles()?.mapNotNull { it.name.toIntOrNull() }?.maxOrNull() ?: 0) + 1
                val stage = File(root, "$id").apply { mkdirs() }
                File(stage, "session.json").writeText(JSONObject().put("package", HiddenApi.getInstanceObject(params, "appPackageName"))
                    .put("state", "open").toString())
                id
            }
            "openSession" -> session(values[0] as Int)
            "getSessionInfo" -> runCatching { info(values[0] as Int) }.getOrNull()
            "getMySessions", "getAllSessions" -> {
                val list = root.listFiles().orEmpty().mapNotNull { it.name.toIntOrNull() }.map(::info)
                Class.forName("android.content.pm.ParceledListSlice").getConstructor(List::class.java).newInstance(list)
            }
            "getStagedSessions" -> Class.forName("android.content.pm.ParceledListSlice")
                .getConstructor(List::class.java).newInstance(emptyList<Any>())
            "abandonSession" -> { dir(values[0] as Int).deleteRecursively(); null }
            "registerCallback", "unregisterCallback", "updateSessionAppIcon", "updateSessionAppLabel" -> null
            "toString" -> "VirtualInstallSessions"
            "asBinder" -> Binder()
            else -> throw UnsupportedOperationException("Virtual installer method: ${method.name}")
        }
    }
    private fun session(id: Int): Any {
        dir(id)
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
                    1, 2 -> { data.readFloat(); response.writeNoException() }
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
                            openWriteBridge(file, offset)
                        } else ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                        response.writeNoException()
                        response.writeTypedObject(fd, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
                    }
                    8 -> response.writeNoException() // close
                    10 -> { dir(id).deleteRecursively(); response.writeNoException() }
                    17 -> { response.writeNoException(); response.writeTypedObject<Parcelable>(null, 0) }
                    else -> return super.onTransact(code, data, reply, flags)
                }
                return true
            }
        }
        return Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, args ->
            val values = args.orEmpty()
            android.util.Log.i("OpenGBoxInstaller", "session=$id method=${method.name}")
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
                    openWriteBridge(file, offset)
                }
                "openRead" -> ParcelFileDescriptor.open(target(), ParcelFileDescriptor.MODE_READ_ONLY)
                "openWriteAppMetadata" -> openWriteBridge(File(dir(id), "app.metadata"), 0)
                "removeAppMetadata" -> { File(dir(id), "app.metadata").delete(); null }
                "setChecksums" -> null // APK signatures are validated by the container installer.
                "getNames" -> dir(id).listFiles().orEmpty().filter { !SessionFileNames.isInternal(it.name) }.map { it.name }.toTypedArray()
                "commit" -> { commit(id, values.filterIsInstance<IntentSender>().first()); null }
                "abandon" -> { dir(id).deleteRecursively(); null }
                "close", "setClientProgress", "addClientProgress" -> null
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
    private fun openWriteBridge(file: File, offset: Long): ParcelFileDescriptor {
        val pair = ParcelFileDescriptor.createSocketPair()
        Thread({
            val server = pair[0]
            try {
                java.io.RandomAccessFile(file, "rw").use { target ->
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
                android.util.Log.w("OpenGBoxInstaller", "Session write bridge failed: ${e.javaClass.simpleName}")
            } finally {
                server.close()
            }
        }, "opengbox-session-write").start()
        return pair[1]
    }
    private fun commit(id: Int, sender: IntentSender) {
        Thread({
            val outcome = runCatching {
                val stage = dir(id)
                val files = stage.listFiles().orEmpty().filter { file ->
                    file.isFile && runCatching { java.util.zip.ZipFile(file).use { it.getEntry("AndroidManifest.xml") != null } }.getOrDefault(false)
                }
                require(files.isNotEmpty()) { "Session has no APK files" }
                val packageName = metadata(id).optString("package")
                val bases = files.filter { file ->
                    val manifest = ManifestLauncher.resolve(file)
                    !manifest.packageName.isNullOrBlank() && manifest.splitName.isNullOrEmpty()
                }
                require(bases.size == 1) { "Session must contain exactly one base APK" }
                val base = bases.single()
                val actualPackage = ManifestLauncher.resolve(base).packageName
                require(packageName.isEmpty() || packageName == actualPackage) { "Session package does not match base APK" }
                kotlinx.coroutines.runBlocking {
                    ContainerEngine.get(context).installer.installSession(base, files.filter { it != base })
                }
            }.getOrElse { InstallOutcome.Failure(it.message ?: "Invalid session") }
            val success = outcome is InstallOutcome.Success
            val result = Intent().putExtra(PackageInstaller.EXTRA_SESSION_ID, id)
                .putExtra(PackageInstaller.EXTRA_STATUS, if (success) PackageInstaller.STATUS_SUCCESS else PackageInstaller.STATUS_FAILURE)
                .putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, if (success) "Installed in container" else (outcome as InstallOutcome.Failure).reason)
            if (outcome is InstallOutcome.Success) result.putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, outcome.app.packageName)
            val meta = metadata(id).put("state", if (success) "installed" else "failed")
                .put("status", result.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE))
                .put("message", result.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
            val atomic = android.util.AtomicFile(File(dir(id), "session.json"))
            val output = atomic.startWrite()
            try {
                output.write(meta.toString().toByteArray(Charsets.UTF_8))
                atomic.finishWrite(output)
            } catch (failure: Exception) {
                atomic.failWrite(output)
                throw failure
            }
            runCatching { sender.sendIntent(context, 0, result, null, null) }
                .onFailure { android.util.Log.w("OpenGBoxInstaller", "Session $id result delivery failed: ${it.javaClass.simpleName}") }
        }, "opengbox-install-$id").start()
    }
}
