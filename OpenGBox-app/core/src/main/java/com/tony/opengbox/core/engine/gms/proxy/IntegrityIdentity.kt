package com.tony.opengbox.core.engine.gms.proxy

import com.tony.opengbox.core.engine.gms.proxy.parcel.AidlParcel
import com.tony.opengbox.core.engine.servicehook.*

/**
 * Binder 身份（`uid << 32 | pid`，与 `android.os.Binder` 的 identity token 同构）。
 *
 * 两种完全不同的东西，别混：
 *
 * 1. **[BinderIdentity] + [IdentityScope]** —— *容器内视图*。guest 以为自己在 `com.foo` 里跑，
 *    容器里任何"读当前调用方是谁"的代码都应该看到 guest 的 uid/pid。这是 GBox 的做法：
 *    在 `onTransact` 里 `Binder.restoreCallingIdentity(uid<<32|pid)`，让同线程内所有
 *    `Binder.getCallingUid()/getCallingPid()` 返回 guest 身份。
 *
 * 2. **[RewriteRules] + [ParcelRewriter]** —— *出站自洽*。真正发出去的 transaction，
 *    内核按**本进程**的 credentials 盖 `sender_euid`（用户态伪造不了），所以服务端看到的
 *    调用方永远是容器进程自己。请求体里如果带了"guest 自己的 uid / 包名"，就必须改成与
 *    真实身份一致，否则就是"声明与事实不符"，典型表现是
 *    `IntegrityServiceException: -7 APP_UID_MISMATCH`。
 */
data class BinderIdentity(val uid: Int, val pid: Int) {

    /** `uid << 32 | pid`，与 `Binder#clearCallingIdentity()` 的返回值同构。 */
    val token: Long get() = (uid.toLong() shl 32) or (pid.toLong() and 0xFFFF_FFFFL)

    override fun toString(): String = "uid=$uid pid=$pid"

    companion object {
        fun fromToken(token: Long): BinderIdentity =
            BinderIdentity((token ushr 32).toInt(), token.toInt())

        fun of(uid: Int, pid: Int): BinderIdentity = BinderIdentity(uid, pid)
    }
}

/**
 * 出站改写规则：把请求体里"guest 自述的值"换成"内核实际盖章的值"。
 *
 * - [intRules]：`from → to`，例如 `guest 被分配到的 uid → Process.myUid()`
 * - [stringRules]：等长的 `from → to`，例如 `guest 包名 → 宿主包名`（长度必须一致，
 *   否则 parcel 布局会变，[ParcelRewriter] 会跳过并记录）
 */
data class RewriteRules(
    val intRules: Map<Int, Int> = emptyMap(),
    val stringRules: Map<String, String> = emptyMap(),
) {
    val isEmpty: Boolean get() = intRules.isEmpty() && stringRules.isEmpty()

    companion object {
        val NONE = RewriteRules()
    }
}

/** 一次改写计划：只描述"哪个偏移改成什么"，不直接动数据，便于先打日志再决定是否执行。 */
data class RewritePlan(
    val ints: List<IntPatch> = emptyList(),
    val strings: List<StringPatch> = emptyList(),
) {
    data class IntPatch(val offset: Int, val from: Int, val to: Int)
    data class StringPatch(val offset: Int, val from: String, val to: String)

    val isEmpty: Boolean get() = ints.isEmpty() && strings.isEmpty()

    fun describe(): String = buildString {
        ints.forEach { append("int@0x%04x %d→%d ".format(it.offset, it.from, it.to)) }
        strings.forEach { append("str@0x%04x \"%s\"→\"%s\" ".format(it.offset, it.from, it.to)) }
        if (isEmpty) append("（无改写）")
    }
}

/**
 * 纯字节层面的改写器（不依赖 android.*，可 JVM 单测）。
 *
 * 只做两件安全的事：
 * - **int32 等值替换**：所有等于 `from` 的 4 字节整数；
 * - **等长字符串替换**：只替换长度完全相同的 String16，绝不改变 parcel 布局。
 *
 * 跳过 binder 对象占用的 16 字节槽位（那里的指针/cookie/flags 可能恰好等于目标值）。
 */
class ParcelRewriter {

    fun plan(bytes: ByteArray, rules: RewriteRules): RewritePlan {
        if (rules.isEmpty) return RewritePlan()

        val reserved = binderSlotOffsets(bytes)
        val ints = ArrayList<RewritePlan.IntPatch>(4)
        rules.intRules.forEach { (from, to) ->
            AidlParcel.findInt(bytes, from).forEach { off ->
                if (off !in reserved) ints += RewritePlan.IntPatch(off, from, to)
            }
        }

        val strings = ArrayList<RewritePlan.StringPatch>(2)
        if (rules.stringRules.isNotEmpty()) {
            AidlParcel.strings16(bytes).forEach { slot ->
                val to = rules.stringRules[slot.value] ?: return@forEach
                // 等长才算安全；不等长直接丢弃（宁可不动，也不要破坏布局）
                if (to.length == slot.value.length) {
                    strings += RewritePlan.StringPatch(slot.offset, slot.value, to)
                }
            }
        }
        return RewritePlan(ints.distinct(), strings.distinct())
    }

    /** 应用计划到副本（原数组不变，可回滚）。 */
    fun apply(bytes: ByteArray, plan: RewritePlan): ByteArray {
        var out = bytes
        plan.ints.forEach { out = AidlParcel.withInt(out, it.offset, it.to) }
        plan.strings.forEach { patch ->
            AidlParcel.withString16SameLength(out, patch.offset, patch.to)?.let { out = it }
        }
        return out
    }

    private fun binderSlotOffsets(bytes: ByteArray): Set<Int> {
        val set = HashSet<Int>()
        AidlParcel.binders(bytes).forEach { slot ->
            for (i in slot.offset until slot.offset + 16 step 4) set += i
        }
        return set
    }
}
