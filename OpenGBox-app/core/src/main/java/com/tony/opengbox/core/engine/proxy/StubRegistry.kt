package com.tony.opengbox.core.engine.proxy

/**
 * 组件桩的索引与命名（**与 GBox 的编码方式一致**）。
 *
 * GBox 的槽位模型：
 * ```
 * stubId = userId * 100000 + idx        // com.vlite.sdk 的 client/server 之间就传这个整数
 * idx    = familyIndex * 100 + slot      // 12 族 × 100 槽
 * ```
 * 类名 = `com.vlite.sdk.proxy.ComponentProxyStubs$<Family><两位十六进制槽号>`。
 *
 * 我们的实现保持同一套编码，便于与逆向结论逐项对照（见 docs/27）。
 */
object StubRegistry {

    /** 每族槽位数（= ComponentProxyStubs.SLOT_COUNT）。 */
    const val SLOTS = ComponentProxyStubs.SLOT_COUNT

    /** userId 的编码基数（GBox 用 100000）。 */
    const val USER_STRIDE = 100_000

    val ACTIVITY_FAMILIES = listOf(
        "Activity",
        "ActivityPortrait",
        "ActivityLandscape",
        "ActivityPIP",
        "ActivityPIPPortrait",
        "ActivityPIPLandscape",
        "ActivityDialog",
        "ActivityDialogLandscape",
    )

    val SERVICE_FAMILIES = listOf("Service", "ForegroundService", "TelecomService")

    const val PROVIDER_FAMILY = "ContentProvider"

    /**
     * GBox 的 `stubId`。
     *
     * 槽位是 1..SLOTS，编码时减一，保证 `stubId` 在 [0, USER_STRIDE) 内连续且可逆
     * （GBox 的槽号从 1 开始、类名却是 01..64，这里保持一致语义）。
     */
    fun stubId(userId: Int, familyIndex: Int, slot: Int): Int {
        val safeSlot = (slot - 1).coerceIn(0, SLOTS - 1)
        return userId * USER_STRIDE + familyIndex * SLOTS + safeSlot
    }

    fun decode(stubId: Int): Triple<Int, Int, Int> {
        val userId = stubId / USER_STRIDE
        val rest = stubId % USER_STRIDE
        return Triple(userId, rest / SLOTS, (rest % SLOTS) + 1)
    }

    fun familyIndexOf(name: String): Int = ComponentProxyStubs.FAMILIES.indexOf(name)

    fun familyName(index: Int): String =
        ComponentProxyStubs.FAMILIES.getOrElse(index) { ACTIVITY_FAMILIES[0] }

    /** 槽号 → 类名后缀（两位十六进制，与 GBox 一致）。 */
    fun slotName(slot: Int): String = "%02x".format(slot.coerceIn(1, SLOTS))

    fun className(family: String, slot: Int): String =
        "com.tony.opengbox.core.engine.proxy.ComponentProxyStubs\$$family${slotName(slot)}"

    fun activityClass(slot: Int): String = className(ACTIVITY_FAMILIES[0], slot)

    fun serviceClass(slot: Int): String = className(SERVICE_FAMILIES[0], slot)

    fun providerClass(slot: Int): String = className(PROVIDER_FAMILY, slot)

    /** 槽位对应的进程名（`:g1..:g64`，与 GBox 的 `:vlappNN` 同一套取模规则）。 */
    fun processFor(slot: Int, processCount: Int = 64): String {
        val safe = if (slot <= 0) 1 else slot
        return ":g${((safe - 1) % processCount) + 1}"
    }

    /** 反查：类名 → (族, 槽)。 */
    fun parseClass(className: String): Pair<String, Int>? {
        val simple = className.substringAfterLast('$').substringAfterLast('.')
        // 必须取**最长**匹配：ActivityPortrait0f 不能先命中 Activity
        val family = ComponentProxyStubs.FAMILIES
            .filter { simple.startsWith(it) && simple.length > it.length }
            .maxByOrNull { it.length }
            ?: return null
        val suffix = simple.removePrefix(family)
        val slot = suffix.toIntOrNull(16) ?: return null
        return family to slot
    }
}
