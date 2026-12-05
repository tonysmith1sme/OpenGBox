package com.tony.opengbox.core.engine.spoof

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * 把剪贴板里的 `content://` Uri **转存到容器自己的缓存**，换成没权限问题的 Uri。
 *
 * 为什么需要：容器剪贴板跨进程共享，但 `ClipData` 里的 Uri 带的是**原应用的读权限**。
 * 目标应用（同一实例里的另一个容器应用）拿到这个 Uri 后，系统会按它自己的身份查权限 ——
 * 容器应用没有真实包名，检查必然失败，表现为"复制了图片/文件，粘贴过去打不开"。
 *
 * 做法：发布时就把内容读出来（此刻我们和源应用同 uid，读得到），落到
 * `cache/clipboard/uris/`，再把 Uri 换成 FileProvider 的 content URI；
 * 所有容器应用同 uid，读我们自己的 provider 不需要授权 —— 粘贴方直接能打开。
 *
 * 读失败（权限/内容已失效）时保留原 Uri，不丢数据，日志里能看到降级。
 */
class ClipboardUriRewriter(
    private val context: Context,
    private val log: (String) -> Unit = {},
) {

    private val authority: String get() = context.packageName + ".updates"

    private fun dir(): File = File(context.cacheDir, "clipboard/uris").apply { mkdirs() }

    /** @return 改写后的 ClipData（没有 Uri 项时原样返回） */
    fun rewrite(clip: ClipData, label: String?): ClipData {
        val count = clip.itemCount
        if (count <= 0) return clip

        var hasUri = false
        var i = 0
        while (i < count) {
            if (clip.getItemAt(i).uri != null) {
                hasUri = true
                break
            }
            i++
        }
        if (!hasUri) return clip

        val description = buildDescription(clip, label)
        val first = replaceItem(clip.getItemAt(0))
        val fresh = ClipData(description, first)
        var j = 1
        while (j < count) {
            fresh.addItem(replaceItem(clip.getItemAt(j)))
            j++
        }
        return fresh
    }

    private fun buildDescription(clip: ClipData, label: String?): ClipDescription {
        val count = clip.description?.mimeTypeCount ?: 0
        val types = ArrayList<String>(count)
        var i = 0
        while (i < count) {
            clip.description?.getMimeType(i)?.let { types.add(it) }
            i++
        }
        if (types.isEmpty()) types.add("*/*")
        return ClipDescription(label ?: "opengbox-clip", types.toTypedArray())
    }

    private fun replaceItem(item: ClipData.Item): ClipData.Item {
        val uri = item.uri ?: return item
        val cached = runCatching { cache(uri) }.getOrNull()
        if (cached == null) {
            log("剪贴板 Uri：无法转存 $uri（保留原 Uri，跨应用可能打不开）")
            return item
        }
        val newUri = runCatching {
            FileProvider.getUriForFile(context, authority, cached)
        }.getOrNull() ?: return item
        log("剪贴板 Uri：已转存为容器内可读的 " + (newUri.lastPathSegment ?: "?"))
        return ClipData.Item(newUri)
    }

    private fun cache(uri: Uri): File? {
        val input = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull() ?: return null
        val name = "clip-" + Integer.toHexString(uri.toString().hashCode()) + ".bin"
        val target = File(dir(), name)
        input.use { src ->
            target.outputStream().use { out -> src.copyTo(out) }
        }
        return target.takeIf { it.length() > 0 }
    }
}
