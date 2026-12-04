package com.tony.opengbox.core.engine.gms.proxy.parcel

/**
 * 离线 Parcel/AIDL 解析器（纯 Kotlin，不依赖任何 android.* 类，可在 JVM 单测里直接跑）。
 *
 * 为什么需要它：
 * [android.os.Parcel] 只能在真机上按**已知**顺序读取；而抓协议阶段我们拿到的是
 * `Parcel.marshall()` 出来的裸字节，不知道对方的 AIDL 定义。此前的做法是"每 4 字节试一次
 * `readStrongBinder()`"，既会错位也可能把随机整数当成句柄。这里改成按 binder 驱动的
 * `flat_binder_object` 魔数做**确定性**定位：
 *
 * ```
 * struct flat_binder_object {   // 32 位 payload 形态，恰好 16 字节
 *     uint32 type;              // BINDER_TYPE_*
 *     union  { uintptr binder; uint32 handle; };   // 本地 binder 指针 / 远端句柄
 *     union  { uintptr cookie; uint32 };           // 本地对象 cookie
 *     uint32 flags;
 * }
 * ```
 *
 * 另外提供 String16/String8/byte[] 的定长解码，以及"尽力而为"的结构化 dump，
 * 用于把真机抓到的一次 transaction 直接读成人能看懂的样子。
 */
object AidlParcel {

    // binder 驱动常量：B_PACK_CHARS('s','b','*',LARGE) 等
    const val TYPE_STRONG_BINDER = 0x73622a85 // 's','b','*'
    const val TYPE_WEAK_BINDER = 0x77622a85 // 'w','b','*'
    const val TYPE_STRONG_HANDLE = 0x73682a85 // 's','h','*'
    const val TYPE_WEAK_HANDLE = 0x77682a85 // 'w','h','*'
    const val TYPE_PTR = 0x70742a85 // 'p','t','*'

    /** 一个 `flat_binder_object` 槽位。 */
    data class BinderSlot(
        val offset: Int,
        val kind: BinderKind,
        /** 本地 binder 指针，或远端句柄号（取决于 [kind]）。 */
        val ref: Int,
        val cookie: Int,
        val flags: Int,
    ) {
        val isLocal: Boolean get() = kind == BinderKind.LOCAL_STRONG || kind == BinderKind.LOCAL_WEAK
        val isOneWay: Boolean get() = flags and 0x1 != 0
    }

    enum class BinderKind { LOCAL_STRONG, LOCAL_WEAK, REMOTE_STRONG, REMOTE_WEAK }

    /** 一个 String16 槽位。 */
    data class StringSlot(val offset: Int, val value: String, val bytes: Int)

    // ---------------------------------------------------------------- 基础读取

    fun intAt(bytes: ByteArray, pos: Int): Int {
        require(pos >= 0 && pos + 4 <= bytes.size) { "越界读 int32 @$pos（size=${bytes.size}）" }
        return (bytes[pos].toInt() and 0xFF) or
            ((bytes[pos + 1].toInt() and 0xFF) shl 8) or
            ((bytes[pos + 2].toInt() and 0xFF) shl 16) or
            ((bytes[pos + 3].toInt() and 0xFF) shl 24)
    }

    private fun kindOf(type: Int): BinderKind? = when (type) {
        TYPE_STRONG_BINDER -> BinderKind.LOCAL_STRONG
        TYPE_WEAK_BINDER -> BinderKind.LOCAL_WEAK
        TYPE_STRONG_HANDLE -> BinderKind.REMOTE_STRONG
        TYPE_WEAK_HANDLE -> BinderKind.REMOTE_WEAK
        else -> null
    }

    fun pad4(n: Int): Int = (n + 3) and 3.inv() // 对齐到 4 字节

    // ---------------------------------------------------------------- 扫描

    /**
     * 找出所有 `flat_binder_object`。
     *
     * 魔数只有 4 个，且都以 `*`(0x2a) 结尾，误判概率可以忽略；按 4 字节步进是安全的，
     * 因为 Parcel 里所有 value 都是 4 字节对齐写入的。
     */
    fun binders(bytes: ByteArray): List<BinderSlot> {
        val out = ArrayList<BinderSlot>(2)
        var pos = 0
        while (pos + 16 <= bytes.size) {
            val kind = kindOf(intAt(bytes, pos))
            if (kind != null) {
                out += BinderSlot(
                    offset = pos,
                    kind = kind,
                    ref = intAt(bytes, pos + 4),
                    cookie = intAt(bytes, pos + 8),
                    flags = intAt(bytes, pos + 12),
                )
                pos += 16
                continue
            }
            pos += 4
        }
        return out
    }

    /** 找出所有等于 [value] 的 int32（用于定位 uid / pid / 错误码等）。 */
    fun findInt(bytes: ByteArray, value: Int): List<Int> {
        val out = ArrayList<Int>(4)
        var pos = 0
        while (pos + 4 <= bytes.size) {
            if (intAt(bytes, pos) == value) out += pos
            pos += 4
        }
        return out
    }

    /**
     * 尝试在 [offset] 处读一个 String16。
     * @return 读到的字符串与**总占用字节数**；不是合法字符串时返回 null。
     */
    fun string16At(bytes: ByteArray, offset: Int): StringSlot? {
        if (offset + 4 > bytes.size) return null
        val len = intAt(bytes, offset)
        if (len < 0) return null
        if (len > 4096) return null
        val dataStart = offset + 4
        val dataEnd = dataStart + len * 2
        if (dataEnd + 2 > bytes.size) return null
        // 末尾必须是 0 终止符
        if (bytes[dataEnd].toInt() != 0 || bytes[dataEnd + 1].toInt() != 0) return null
        val chars = CharArray(len)
        for (i in 0 until len) {
            val lo = bytes[dataStart + i * 2].toInt() and 0xFF
            val hi = bytes[dataStart + i * 2 + 1].toInt() and 0xFF
            val c = lo or (hi shl 8)
            // 只接受可打印字符：排除 0x00（字符串内部不该有 NUL）与控制字符
            if (c == 0) return null
            if (c < 0x20 && c != 0x0A && c != 0x09) return null
            if (c == 0x7F) return null
            chars[i] = c.toChar()
        }
        return StringSlot(offset, String(chars), pad4(4 + len * 2 + 2))
    }

    /**
     * 找出所有像 String16 的片段（用于 dump）。
     *
     * **注意**：字符串定位是启发式的（靠"长度前缀 + 0 终止符"），不像 binder 那样有魔数可以确定性判定。
     * 典型误判：一个值为 1 的 int32 后面紧跟 `0x0042`（下一个字符串的长度低两位）会被读成长度 1 的 "B"。
     * 因此这里用 [minChars] 过滤掉短候选——协议里我们真正关心的描述符/包名/nonce 都远长于 3 个字符。
     */
    fun strings16(bytes: ByteArray, minChars: Int = 3): List<StringSlot> {
        val out = ArrayList<StringSlot>(8)
        var pos = 0
        while (pos + 4 <= bytes.size) {
            val slot = string16At(bytes, pos)
            if (slot != null && slot.value.length >= minChars) {
                out += slot
                pos += slot.bytes
            } else {
                pos += 4
            }
        }
        return out
    }

    // ---------------------------------------------------------------- 描述

    /** 结构化 dump：把一次 transaction 的入参读成人类可读的逐行结构。 */
    fun describe(bytes: ByteArray, maxLines: Int = 64): String {
        val bindersByOffset = binders(bytes).associateBy { it.offset }
        val sb = StringBuilder("parcel size=${bytes.size}\n")
        var pos = 0
        var lines = 0
        while (pos + 4 <= bytes.size && lines < maxLines) {
            val binder = bindersByOffset[pos]
            if (binder != null) {
                sb.append(
                    "  @%04x  %-13s ref=0x%08x cookie=0x%08x flags=0x%x%s\n".format(
                        pos,
                        binder.kind.name,
                        binder.ref,
                        binder.cookie,
                        binder.flags,
                        if (binder.isOneWay) "(oneway)" else "",
                    ),
                )
                pos += 16
                lines++
                continue
            }
            val str = string16At(bytes, pos)
            if (str != null && str.value.length >= 3) {
                sb.append("  @%04x  str16(%d)      %s\n".format(pos, str.value.length, quote(str.value)))
                pos += str.bytes
                lines++
                continue
            }
            val v = intAt(bytes, pos)
            sb.append("  @%04x  int32         %d (0x%08x)\n".format(pos, v, v))
            pos += 4
            lines++
        }
        if (pos < bytes.size) sb.append("  … 余下 ${bytes.size - pos} 字节未展开\n")
        return sb.toString()
    }

    private fun quote(s: String): String =
        if (s.length <= 96) "\"$s\"" else "\"${s.take(96)}…\"(${s.length})"

    fun hex(bytes: ByteArray, limit: Int = 128): String =
        bytes.copyOfRange(0, minOf(bytes.size, limit)).joinToString("") { "%02x".format(it) }

    // ---------------------------------------------------------------- 改写

    /** 在**副本**上写一个 int32，返回新数组（原数组不变，便于对比与回滚）。 */
    fun withInt(bytes: ByteArray, offset: Int, value: Int): ByteArray {
        require(offset >= 0 && offset + 4 <= bytes.size) { "越界写 int32 @$offset" }
        val copy = bytes.copyOf()
        copy[offset] = (value and 0xFF).toByte()
        copy[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        copy[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        copy[offset + 3] = ((value ushr 24) and 0xFF).toByte()
        return copy
    }

    /**
     * 等长替换一个 String16（长度不变才能原地改，否则字节数会变，必须重建 parcel）。
     * @return 新数组；长度不同返回 null。
     */
    fun withString16SameLength(bytes: ByteArray, offset: Int, newValue: String): ByteArray? {
        val slot = string16At(bytes, offset) ?: return null
        if (slot.value.length != newValue.length) return null
        val copy = bytes.copyOf()
        for (i in newValue.indices) {
            val c = newValue[i].code
            copy[offset + 4 + i * 2] = (c and 0xFF).toByte()
            copy[offset + 4 + i * 2 + 1] = ((c ushr 8) and 0xFF).toByte()
        }
        return copy
    }

    /** 生成一个 String16 的字节表示（写测试数据 / 构造回包用）。 */
    fun encodeString16(value: String): ByteArray {
        val body = 4 + value.length * 2 + 2
        val out = ByteArray(pad4(body))
        write(out, 0, value.length)
        for (i in value.indices) {
            val c = value[i].code
            out[4 + i * 2] = (c and 0xFF).toByte()
            out[4 + i * 2 + 1] = ((c ushr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun write(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    /** 生成一个 `flat_binder_object`（构造测试数据用）。 */
    fun encodeBinderObject(kind: BinderKind, ref: Int, cookie: Int = 0, flags: Int = 0): ByteArray {
        val out = ByteArray(16)
        write(out, 0, kindOfReverse(kind))
        write(out, 4, ref)
        write(out, 8, cookie)
        write(out, 12, flags)
        return out
    }

    private fun kindOfReverse(kind: BinderKind): Int = when (kind) {
        BinderKind.LOCAL_STRONG -> TYPE_STRONG_BINDER
        BinderKind.LOCAL_WEAK -> TYPE_WEAK_BINDER
        BinderKind.REMOTE_STRONG -> TYPE_STRONG_HANDLE
        BinderKind.REMOTE_WEAK -> TYPE_WEAK_HANDLE
    }
}
