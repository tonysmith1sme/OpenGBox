package com.tony.opengbox.core.engine.proxy

import android.content.ComponentName
import android.content.Context
import java.io.File

/**
 * 槽位/实例 → 独立进程的映射（GBox 的 `:vlapp01..64` 的等价物）。
 *
 * 为什么需要独立进程：
 * - **崩溃隔离**：一个 guest 崩了不该把宿主 UI 和其它 guest 一起带走；
 * - **静态状态隔离**：两个应用里的同名库、单例、`System.loadLibrary` 互不干扰；
 * - **native hook 独占**：IO/属性 hook 是**进程级**的，一个进程里只有"自己的"应用时，
 *   hook 集合就只属于它，不会被别的应用"看见"或影响。
 *
 * 现实约束：Android 的进程由 **manifest 的 `android:process`** 决定，无法在运行期指定。
 * 所以只能"预先声明若干带 `android:process` 的空壳组件"（GBox 声明了 1,200 个组件桩，
 * 这里用 [COUNT] 个进程 × 每个 1 个入口页 + 1 个服务）。
 *
 * 约定：
 * - 宿主 UI 始终在**主进程**；
 * - 每个 guest 实例尽量独占一个 `:gN`（见 [ProcessSlotStore]），
 *   数量超过 [COUNT] 时才按"最少占用"共享；
 * - 同包名不同实例**必须**不同进程（它们 guest 侧路径完全相同，无法靠映射区分）。
 */
object SlotProcesses {

    /** 声明的 guest 进程数（必须与 `core/src/main/AndroidManifest.xml` 一致）。 */
    const val COUNT = 64

    /** 按实例号直接映射（保底规则，不需要分配表时用它）。 */
    fun indexForInstance(instanceId: Int): Int {
        val safe = if (instanceId <= 0) 1 else instanceId
        return ((safe - 1) % COUNT) + 1
    }

    /** `null` 表示宿主主进程。 */
    fun processName(index: Int): String? = if (index <= 0) null else ":g$index"

    fun activityClassName(index: Int): String {
        val safe = index.coerceIn(1, COUNT)
        return "com.tony.opengbox.core.engine.proxy.Slot${safe}Activity"
    }

    fun serviceClassName(index: Int): String {
        val safe = index.coerceIn(1, COUNT)
        return "com.tony.opengbox.core.engine.servicehook.SlotService$safe"
    }

    fun receiverClassName(index: Int): String =
        "com.tony.opengbox.core.engine.systemservice.SlotReceiver${index.coerceIn(1, COUNT)}"

    /** 给某个 guest 分配承载它的容器页组件。 */
    fun component(hostPackage: String, slot: Int): ComponentName =
        ComponentName(hostPackage, activityClassName(indexForSlot(slot)))

    /** 按实例号分配入口页（不需要独占分配时的保底路径）。 */
    fun componentForInstance(hostPackage: String, instanceId: Int): ComponentName =
        ComponentName(hostPackage, activityClassName(indexForInstance(instanceId)))

    /** 按**已分配的进程下标**取入口页（独占分配的主路径）。 */
    fun componentForIndex(hostPackage: String, index: Int): ComponentName =
        ComponentName(hostPackage, activityClassName(index))

    fun indexForSlot(slot: Int): Int {
        val safe = if (slot <= 0) 1 else slot
        return ((safe - 1) % COUNT) + 1
    }

    fun indexOf(app: com.tony.opengbox.core.engine.model.InstalledApp?): Int = indexForInstance(app?.instanceId ?: 1)

    /** 当前进程名（`/proc/self/cmdline` → `包名` 或 `包名:g3`）。 */
    fun currentProcessName(fallbackPackage: String): String = runCatching {
        File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n')
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: fallbackPackage

    /** 当前进程的下标（主进程返回 0）。 */
    fun currentIndex(packageName: String): Int {
        val name = currentProcessName(packageName)
        val match = Regex(":g(\\d+)$").find(name) ?: return 0
        return match.groupValues[1].toIntOrNull() ?: 0
    }

    /** 当前进程是否 guest 进程（带 `:gN` 后缀）。 */
    fun isGuestProcess(processName: String): Boolean =
        Regex(":g[1-9][0-9]*$").containsMatchIn(processName)
}
