package com.tony.opengbox.core.engine.gms.proxy

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.RemoteException
import android.util.Log
import java.io.File
import java.io.FileDescriptor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Binder 协议抓取（M2.5）：
 *
 * 把 guest 的 `ServiceConnection` 包一层，把 GMS 返回的真实 Binder 换成 [TracingBinder]，
 * 于是 guest（例如 Play Core SDK）每次 `transact` 都会先被记录：接口描述符、transaction code、
 * 参数与回包的十六进制预览。
 *
 * 输出：logcat tag `OpenGBoxTrace` + `files/trace/<pkg>-<time>.log`。
 */
class TraceSink(private val context: Context, private val packageName: String) {

    private val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    private val file: File by lazy {
        File(context.filesDir, "trace").mkdirs()
        File(context.filesDir, "trace/$packageName-$stamp.log")
    }

    @Synchronized
    fun write(line: String) {
        Log.i(TAG, line)
        runCatching { file.appendText(line + "\n") }
    }

    fun path(): String = file.absolutePath

    companion object {
        const val TAG = "OpenGBoxTrace"
    }
}

/**
 * 实现 [IBinder] 接口（`Binder.transact` 是 final，不能继承覆盖），
 * 所有调用透传给真实 Binder，只额外记录 transact 的输入输出。
 */
class TracingBinder(
    private val real: IBinder,
    private val tag: String,
    private val sink: TraceSink,
) : IBinder {

    private var count = 0

    override fun getInterfaceDescriptor(): String? =
        runCatching { real.interfaceDescriptor }.getOrNull()

    override fun queryLocalInterface(descriptor: String): IInterface? =
        runCatching { real.queryLocalInterface(descriptor) }.getOrNull()

    override fun isBinderAlive(): Boolean = runCatching { real.isBinderAlive }.getOrDefault(false)

    override fun pingBinder(): Boolean = runCatching { real.pingBinder() }.getOrDefault(false)

    override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
        runCatching { real.linkToDeath(recipient, flags) }
    }

    override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int): Boolean =
        runCatching { real.unlinkToDeath(recipient, flags) }.getOrDefault(false)

    override fun dump(fd: FileDescriptor, args: Array<out String>?) {
        runCatching { real.dump(fd, args) }
    }

    override fun dumpAsync(fd: FileDescriptor, args: Array<out String>?) {
        runCatching { real.dumpAsync(fd, args) }
    }

    override fun transact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        count++
        val where = "$tag #$count code=$code flags=$flags desc=${getInterfaceDescriptor()}"
        sink.write("→ $where data=${preview(data)}")
        return try {
            val ok = real.transact(code, data, reply, flags)
            sink.write("← $where ok=$ok reply=${reply?.let { preview(it) } ?: "<null>"}")
            ok
        } catch (e: RemoteException) {
            sink.write("← $where RemoteException=${e.message}")
            throw e
        }
    }

    private fun preview(parcel: Parcel): String {
        val raw = runCatching { parcel.marshall() }.getOrNull()
            ?: return "<unmarshallable size=${parcel.dataSize()}>"
        val n = minOf(raw.size, 256)
        val hex = raw.copyOfRange(0, n).joinToString("") { "%02x".format(it) }
        return "size=${raw.size} hex=$hex"
    }
}

/** 把 onServiceConnected 里的 Binder 换成 TracingBinder。 */
class TracingConnection(
    private val real: ServiceConnection,
    private val tag: String,
    private val sink: TraceSink,
) : ServiceConnection {

    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
        if (service == null) {
            real.onServiceConnected(name, null)
            return
        }
        val desc = runCatching { service.interfaceDescriptor }.getOrNull()
        sink.write("≡ connected $tag component=${name?.flattenToShortString()} desc=$desc")
        real.onServiceConnected(name, TracingBinder(service, tag, sink))
    }

    override fun onServiceDisconnected(name: ComponentName?) {
        sink.write("≡ disconnected $tag component=${name?.flattenToShortString()}")
        real.onServiceDisconnected(name)
    }

    override fun onBindingDied(name: ComponentName?) {
        runCatching { real.onBindingDied(name) }
    }
}

/** 抓取开关（设置页可切换；debug 包默认开启，便于真机抓协议）。 */
class TraceSettings(context: Context) {
    private val sp = context.getSharedPreferences("opengbox_trace", Context.MODE_PRIVATE)
    private val debugBuild = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    var enabled: Boolean
        get() = sp.getBoolean("enabled", debugBuild)
        set(value) = sp.edit().putBoolean("enabled", value).apply()
}
