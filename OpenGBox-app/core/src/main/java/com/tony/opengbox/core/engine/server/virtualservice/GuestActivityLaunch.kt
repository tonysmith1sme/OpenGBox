package com.tony.opengbox.core.engine.server.virtualservice

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle

/**
 * Activity.attach 后要通过框架的 performCreate 进入 onCreate。直接反射 onCreate
 * 会漏掉 Application 的 onActivityPreCreated / onActivityPostCreated 等回调。
 * 例如新版 Play 商店会在前置回调里保存启动时间，在 onCreate 里计算耗时。
 *
 * 进入回调后不可换一种方式重试，否则会重复创建同一页面。
 */
internal fun Instrumentation.launchGuestActivity(
    activity: Activity,
    restored: Bundle?,
    onCreateFailure: (Throwable) -> Unit = { throw it },
) {
    try {
        callActivityOnCreate(activity, restored)
    } catch (failure: Throwable) {
        onCreateFailure(failure)
    }
    if (activity.isFinishing || activity.isDestroyed) return
    callActivityOnStart(activity)
    if (activity.isFinishing || activity.isDestroyed) return
    if (restored != null) {
        callActivityOnRestoreInstanceState(activity, restored)
        if (activity.isFinishing || activity.isDestroyed) return
    }
    callActivityOnPostCreate(activity, restored)
}

/** Instrumentation 设置 Activity 的恢复状态。Fragment 的后续恢复由 onPostResume 驱动。 */
internal fun Instrumentation.resumeGuestActivity(activity: Activity, postResume: (Activity) -> Unit) {
    if (activity.isFinishing || activity.isDestroyed) return
    callActivityOnResume(activity)
    if (!activity.isFinishing && !activity.isDestroyed) postResume(activity)
}
