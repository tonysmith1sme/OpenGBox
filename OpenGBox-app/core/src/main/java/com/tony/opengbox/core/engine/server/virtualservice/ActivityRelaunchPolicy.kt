package com.tony.opengbox.core.engine.server.virtualservice

/**
 * 启动模式与重建策略（对应 GBox `server/virtualservice` 里的 Relaunch 处理）。
 *
 * 容器里 guest 的 `launchMode` 必须由**我们**解释，因为系统只看到一个宿主页面：
 * 系统不会替 guest 做 `singleTop`/`singleTask` 的复用，也不会回 `onNewIntent`。
 *
 * 这张表就是回答"这次启动该干什么"：
 * ```
 * standard         → 总是新建
 * singleTop        → 栈顶已经是它 → 复用 + onNewIntent；否则新建
 * singleTask       → 栈里已有它 → 清到它 + onNewIntent；否则新建
 * singleInstance   → 独占栈 → 复用 + onNewIntent（其它任务不受影响）
 * ```
 * 纯逻辑，所以"启动模式实现错了"这种问题能在单测里先抓出来，而不是靠上机点。
 */
object ActivityRelaunchPolicy {

    /** 与 `android:launchMode` 对齐（含 `singleTop` 等）。 */
    enum class LaunchMode { STANDARD, SINGLE_TOP, SINGLE_TASK, SINGLE_INSTANCE;

        companion object {
            fun of(raw: Int): LaunchMode = when (raw) {
                1 -> SINGLE_TOP
                2 -> SINGLE_TASK
                3 -> SINGLE_INSTANCE
                else -> STANDARD
            }

            fun of(raw: String?): LaunchMode = when (raw?.lowercase()) {
                "singletop" -> SINGLE_TOP
                "singletask" -> SINGLE_TASK
                "singleinstance" -> SINGLE_INSTANCE
                else -> STANDARD
            }
        }
    }

    /** 本次启动的动作。 */
    enum class Action {
        /** 新建实例并压栈。 */
        NEW_INSTANCE,

        /** 复用栈顶，走 `onNewIntent`。 */
        REUSE_TOP,

        /** 清掉它之上的页面并复用，走 `onNewIntent`。 */
        CLEAR_TOP_AND_REUSE,

        /** 复用已有实例（不动栈），走 `onNewIntent`。 */
        REUSE_EXISTING,
    }

    data class Decision(val action: Action, val reason: String) {
        /** 是否需要调用 guest 的 `onNewIntent`。 */
        val deliversNewIntent: Boolean get() = action != Action.NEW_INSTANCE

        /** 是否需要清栈（只清到目标为止）。 */
        val clearsAbove: Boolean get() = action == Action.CLEAR_TOP_AND_REUSE
    }

    /**
     * @param mode guest 声明的启动模式
     * @param atTop 目标是否已在栈顶
     * @param inStack 目标是否已在当前任务的栈里
     * @param allowReuse 是否允许复用（如 `FLAG_ACTIVITY_NEW_TASK` + 该任务不可复用时为 false）
     */
    fun decide(mode: LaunchMode, atTop: Boolean, inStack: Boolean, allowReuse: Boolean = true): Decision =
        when {
            !allowReuse -> Decision(Action.NEW_INSTANCE, "调用方要求新实例")
            mode == LaunchMode.STANDARD -> Decision(Action.NEW_INSTANCE, "standard 总是新建")
            atTop -> Decision(Action.REUSE_TOP, "${mode.name} 且已在栈顶")
            mode == LaunchMode.SINGLE_TOP -> Decision(Action.NEW_INSTANCE, "singleTop 但不在栈顶")
            mode == LaunchMode.SINGLE_TASK ->
                if (inStack) Decision(Action.CLEAR_TOP_AND_REUSE, "singleTask 已在栈内，清到它")
                else Decision(Action.NEW_INSTANCE, "singleTask 但不在栈内")
            mode == LaunchMode.SINGLE_INSTANCE ->
                if (inStack) Decision(Action.REUSE_EXISTING, "singleInstance 复用已有实例")
                else Decision(Action.NEW_INSTANCE, "singleInstance 首次启动")
            else -> Decision(Action.NEW_INSTANCE, "默认新建")
        }
}
