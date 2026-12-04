package com.tony.opengbox.core.runtime

import android.content.ComponentName
import com.tony.opengbox.core.model.InstalledApp
import java.io.File

/**
 * 槽位 → 独立进程的映射（GBox 的 `:vlapp01..64` 的等价物）。
 *
 * 为什么需要独立进程：
 * - **崩溃隔离**：一个 guest 崩了不该把宿主 UI 和其它 guest 一起带走；
 * - **静态状态隔离**：两个应用里的同名库、单例、`System.loadLibrary` 互不干扰；
 * - **部分应用/游戏会检查"我是不是独立进程"**，主进程里跑会被判异常。
 *
 * 现实约束：Android 的进程由 **manifest 的 `android:process`** 决定，无法在运行期指定。
 * 所以只能"预先声明若干带 `android:process` 的空壳 Activity"（GBox 声明了 1,200 个组件桩，
 * 这里用 8 个进程 × 每个 1 个入口页的最小集）。
 *
 * 约定：
 * - 宿主 UI 始终在**主进程**；
 * - 每个 guest 按自己的 `slot`（1..16）落到 `:g1..:g8`；
 * - 同一进程可以承载多个 guest（槽位取模），因为它们的 ClassLoader/实例本来就是隔离的。
 */
object SlotProcesses {

    /** 声明的 guest 进程数（必须与 `core/src/main/AndroidManifest.xml` 一致）。 */
    const val COUNT = 8

    /** slot 从 1 开始；映射到 1..COUNT（0 保留给宿主主进程）。 */
    fun indexFor(slot: Int): Int {
        val safe = if (slot <= 0) 1 else slot
        return ((safe - 1) % COUNT) + 1
    }

    /** `null` 表示宿主主进程。 */
    fun processName(index: Int): String? = if (index <= 0) null else ":g$index"

    fun activityClassName(index: Int): String {
        val safe = index.coerceIn(1, COUNT)
        return "com.tony.opengbox.core.runtime.Slot${safe}Activity"
    }

    /**
     * **多开安全**的进程下标：按实例号分配，保证同一包名的不同实例永远落在不同进程。
     *
     * 为什么不用槽位：槽位是按"安装顺序"分配的，两个实例的槽位可能对 8 取模后相同；
     * 而实例号 1..8 与进程数 1..8 一一对应，天然不撞车（实例上限也是 8）。
     */
    fun indexForInstance(instanceId: Int): Int {
        val safe = if (instanceId <= 0) 1 else instanceId
        return ((safe - 1) % COUNT) + 1
    }

    /** 给某个 guest 分配承载它的容器页组件。 */
    fun component(hostPackage: String, slot: Int): ComponentName =
        ComponentName(hostPackage, activityClassName(indexFor(slot)))

    /** 按实例号分配入口页（多开时用它）。 */
    fun componentForInstance(hostPackage: String, instanceId: Int): ComponentName =
        ComponentName(hostPackage, activityClassName(indexForInstance(instanceId)))

    fun indexOf(app: InstalledApp?): Int = indexFor(app?.slot ?: 1)

    /** 当前进程名（`/proc/self/cmdline` → `包名` 或 `包名:g3`）。 */
    fun currentProcessName(fallbackPackage: String): String = runCatching {
        File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n')
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: fallbackPackage

    /** 当前进程是否 guest 进程（带 `:gN` 后缀）。 */
    fun isGuestProcess(processName: String): Boolean =
        Regex(":g[1-9][0-9]*$").containsMatchIn(processName)
}
