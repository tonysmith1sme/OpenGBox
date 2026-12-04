package com.tony.opengbox.core.engine.proxy

/**
 * 容器内跳转信号（同进程共享）。
 *
 * 用途：判断某个 guest 页面在 `onCreate` 期间**是否已经发起过新的容器页跳转**。
 *
 * 典型场景：microG Play Store 的 `MainActivity` 是纯路由页 ——
 * `onCreate` 里 `startActivity(目标)` 然后 `finish()`。如果 `finish()` 之前的
 * 语句被容器环境的异常打断（例如 Toast 加窗口被 WMS 拒绝抛
 * `RuntimeException: Adding window failed`），这个路由页就会永远留在栈上，
 * 并且在本进程后续 resume 时**盖住刚刚打开的新页**。
 *
 * 有了这个信号，容器就能在"跳转已发生 + onCreate 被打断"时主动关掉旧页，
 * 而不是让用户看到一个空白页压在正常页面上面。
 */
object ContainerLaunchSignal {

    @Volatile
    private var counter: Long = 0

    fun bump() {
        counter++
    }

    fun snapshot(): Long = counter
}
