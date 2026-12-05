package com.tony.opengbox.core.engine.systemservice

import android.app.PictureInPictureParams

/**
 * guest 的画中画请求 → 当前容器页。
 *
 * 为什么需要桥：guest 的 Activity 不在 WMS 里，`mToken` 为 null，
 * `Activity.enterPictureInPictureMode()` 会以 "Bad token" 失败（真机/模拟器实测）。
 * 唯一能进画中画的是**宿主真实 Activity**（[com.tony.opengbox.core.engine.proxy.ProxyActivity]），
 * 所以 guest 的调用要在 AM/ATMS 代理里改投到当前页。
 *
 * 页面自己注册/注销（`onCreate`/`onDestroy`），栈顶即"当前页"——与系统里
 * "画中画作用在最上面的 Activity"的语义一致。
 */
object GuestPipBridge {

    /** 能承接画中画的容器页。 */
    interface Target {
        /** @return true 表示请求已受理（异步入画中画） */
        fun enterPip(params: PictureInPictureParams?): Boolean

        /** 更新画中画参数（动作按钮/宽高比）。已受理返回 true。 */
        fun updatePipParams(params: PictureInPictureParams?): Boolean
    }

    private val targets = ArrayList<Target>()

    @Synchronized
    fun register(target: Target) {
        targets.remove(target)
        targets.add(target)
    }

    @Synchronized
    fun unregister(target: Target) {
        targets.remove(target)
    }

    /** 栈顶页（没有页时返回 null）。 */
    @Synchronized
    fun current(): Target? = targets.lastOrNull()

    @Synchronized
    fun activeCount(): Int = targets.size

    fun enter(params: PictureInPictureParams?): Boolean = current()?.enterPip(params) == true

    fun update(params: PictureInPictureParams?): Boolean = current()?.updatePipParams(params) == true

    /** 测试用：清空登记。 */
    @Synchronized
    fun reset() = targets.clear()
}
