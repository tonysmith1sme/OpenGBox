package com.tony.opengbox.core.engine.spoof

import android.content.ClipData
import android.os.Parcel
import java.io.File

/**
 * **跨进程**容器剪贴板（文件后备 + 进程内缓存）。
 *
 * 为什么需要：容器里每个应用跑在独立的 `:gN` 进程，如果剪贴板只放在进程内存里，
 * "容器内 A 应用复制 → B 应用粘贴"就不成立（真机上是全设备共享的）。
 * 同时它必须**永远不碰宿主**剪贴板。
 *
 * 做法：把 `ClipData` 写成 Parcel 字节，原子落盘到宿主私有目录（所有槽位进程同 uid、同路径）：
 * ```
 * 写：<dir>/clip.tmp 写好 → rename 成 <dir>/clip.bin（同分区原子，读方看不到半截）
 * 读：按 mtime 判断是否要重新解析；解析结果放进程内缓存（[ContainerClipboard]）
 * ```
 * 进程死亡也不丢：下一次任意槽位进程都能读到。
 *
 * 已知限制：`ClipData` 里的 `content://` Uri 跨应用时**没有传递读权限**，
 * 纯文本 / Intent 类剪贴内容正常，Uri 类在目标应用里会读失败。
 */
class ContainerClipboardStore(
    private val dir: File,
    private val log: (String) -> Unit = {},
) {

    /** 进程内缓存（同一进程反复粘贴不必读盘）。 */
    private val cache = ContainerClipboard()

    private val file: File get() = File(dir, "clip.bin")
    private val metaFile: File get() = File(dir, "clip.meta")

    @Volatile
    private var cachedStamp: Long = -1L

    /** 写入容器剪贴板（所有槽位进程可见）。返回是否发生了变化。 */
    @Synchronized
    fun publish(data: ClipData?, label: String? = null): Boolean {
        if (data == null) {
            clear()
            return true
        }
        val changed = cache.set(data, label)
        return runCatching {
            dir.mkdirs()
            val bytes = runCatching { marshall(data) }.getOrElse {
                log("容器剪贴板：序列化失败 ${it.javaClass.simpleName}，只在当前进程内可用")
                return changed
            }
            val tmp = File(dir, "clip.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                // rename 失败（少见）：退化成直接覆盖
                file.writeBytes(bytes)
                tmp.delete()
            }
            metaFile.writeText("${System.currentTimeMillis()}\n${label.orEmpty()}")
            cachedStamp = file.lastModified()
            changed
        }.getOrElse {
            log("容器剪贴板：写入失败 ${it.javaClass.simpleName}: ${it.message}")
            changed
        }
    }

    /** 读容器剪贴板（可能是其它槽位进程写入的）。 */
    @Synchronized
    fun latest(): ClipData? {
        val f = file
        if (!f.isFile) return cache.get() as? ClipData
        val stamp = f.lastModified()
        if (stamp == cachedStamp && cache.has()) return cache.get() as? ClipData
        val restored = runCatching {
            val bytes = f.readBytes()
            unmarshall(bytes)
        }.getOrElse {
            log("容器剪贴板：解析失败 ${it.javaClass.simpleName}，当作空")
            null
        }
        cachedStamp = stamp
        cache.set(restored, readLabel())
        return restored
    }

    @Synchronized
    fun clear() {
        runCatching { file.delete() }
        runCatching { metaFile.delete() }
        cache.clear()
        cachedStamp = -1L
    }

    /** 诊断：谁在什么时候写的（不打印正文）。 */
    @Synchronized
    fun describe(): String {
        val scope = "实例目录 ${dir.name}"
        if (!file.isFile && !cache.has()) return "容器剪贴板：空（$scope）"
        val label = readLabel()
        val current = cache.get()
        val stamp = runCatching { metaFile.readLines().firstOrNull()?.toLongOrNull() }
            .getOrNull() ?: file.lastModified()
        return "容器剪贴板：${current?.javaClass?.simpleName ?: "未知"}" +
            (if (label.isBlank()) "" else "（$label）") +
            "，更新于 $stamp（$scope，跨进程共享，不写宿主）"
    }

    /** 当前内容是不是「别的应用写进来的」（用于诊断跨进程共享是否生效）。 */
    @Synchronized
    fun labelOfCurrent(): String = readLabel()

    private fun readLabel(): String = runCatching {
        metaFile.readLines().getOrNull(1).orEmpty()
    }.getOrDefault("")

    private fun marshall(data: ClipData): ByteArray {
        val parcel = Parcel.obtain()
        return try {
            data.writeToParcel(parcel, 0)
            parcel.marshall()
        } finally {
            parcel.recycle()
        }
    }

    private fun unmarshall(bytes: ByteArray): ClipData? {
        if (bytes.isEmpty()) return null
        val parcel = Parcel.obtain()
        return try {
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            ClipData.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }
}
