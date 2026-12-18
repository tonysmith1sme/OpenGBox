package com.tony.opengbox.core.engine.proxy

import android.app.Activity
import android.app.Service
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.IBinder
import android.os.Bundle
import com.tony.opengbox.core.engine.server.virtualservice.GuestProviderPort
import com.tony.opengbox.core.engine.client.*

/**
 * 组件桩的基类（对应 GBox 的 `com.vlite.sdk.proxy.i` 与 `StubService`/`StubContentProvider`）。
 *
 * GBox 的桩 Activity 在 `onCreate` 里只有一件事：**要么交给客户端接管，要么立刻结束自己**
 * （`com.vlite.sdk.compat.c.r()` 判断是否需要接管，否则 `finishAndRemoveTask()`）。
 * 这样做的好处是：系统眼里确实启动了一个真实 Activity（有 token、有任务栈），
 * 容器只需要在"接管"这条分支里把 guest 的类接上去。
 *
 * 我们的演进路径：
 * - 现在：与 GBox 一致 —— 桩存在、可被系统启动；
 * - 下一步：接管分支里去 `GuestAppRuntime` 取实例，把 guest Activity/Service 挂上来。
 *
 * 目前接管逻辑留白（直接结束），因为渲染接管依赖 ActivityThread 托管改造，
 * 属于结构对齐的后续轮次（见 docs/27 路线图 R3）。
 */
abstract class StubActivityBase : Activity() {

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        // 与 GBox 的 i.onCreate 行为对齐：不接管就立刻结束，避免留下空壳任务
        if (!StubDispatch.onStubActivityCreated(this, intent)) {
            runCatching { finishAndRemoveTask() }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        StubDispatch.onStubActivityNewIntent(this, intent)
    }
}

/** 桩 Service 基类（对应 GBox 的 `StubService`）。 */
abstract class StubServiceBase : Service() {
    override fun onBind(intent: Intent?): IBinder? = StubDispatch.onStubServiceBind(this, intent)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        StubDispatch.onStubServiceStart(this, intent)
        return START_STICKY
    }
}

/** 桩 ContentProvider 基类（对应 GBox 的 `StubContentProvider`）。 */
abstract class StubContentProvider : ContentProvider() {

    override fun onCreate(): Boolean = StubDispatch.onStubProviderCreate(this)

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? =
        if (method == GuestProviderPort.ACQUIRE) GuestProviderPort.serve(this, arg, extras)
        else super.call(method, arg, extras)

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = StubDispatch.onStubProviderQuery(uri)

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}

/**
 * 桩 → 容器 的分发点。
 *
 * 这一层就是 GBox `com.vlite.sdk.client.*`（客户端）与 `server.*`（服务端）之间的接口。
 * 目前先留空实现并打日志，保证"结构就位、行为可演进"。
 */
object StubDispatch {

    private const val TAG = "OpenGBoxStub"

    @Volatile
    var handler: Handler? = null

    interface Handler {
        /** @return true 表示已接管（不要结束桩 Activity） */
        fun onActivityCreated(activity: Activity, intent: Intent?): Boolean

        fun onActivityNewIntent(activity: Activity, intent: Intent?)

        fun onServiceBind(service: Service, intent: Intent?): IBinder?

        fun onServiceStart(service: Service, intent: Intent?)

        fun onProviderCreate(provider: ContentProvider): Boolean

        fun onProviderQuery(uri: Uri): Cursor?
    }

    fun onStubActivityCreated(activity: Activity, intent: Intent?): Boolean {
        val h = handler
        val handled = if (h == null) {
            android.util.Log.i(TAG, "stub activity: ${activity.javaClass.simpleName}（未接客端，结束）")
            false
        } else {
            runCatching { h.onActivityCreated(activity, intent) === true }.getOrDefault(false)
        }
        // 结构对齐：桩层不直接耦合业务，改为广播事件（GBox 的 com.vlite.sdk.event）
        com.tony.opengbox.core.engine.event.EngineEventBus.publish(
            com.tony.opengbox.core.engine.event.EngineEvent.StubActivityCreated(
                stubClass = activity.javaClass.name,
                handled = handled,
            ),
        )
        return handled
    }

    fun onStubActivityNewIntent(activity: Activity, intent: Intent?) {
        runCatching { handler?.onActivityNewIntent(activity, intent) }
    }

    fun onStubServiceBind(service: Service, intent: Intent?): IBinder? {
        val binder = runCatching { handler?.onServiceBind(service, intent) }.getOrNull()
        com.tony.opengbox.core.engine.event.EngineEventBus.publish(
            com.tony.opengbox.core.engine.event.EngineEvent.StubServiceBound(
                stubClass = service.javaClass.name,
                hasBinder = binder != null,
            ),
        )
        return binder
    }

    fun onStubServiceStart(service: Service, intent: Intent?) {
        runCatching { handler?.onServiceStart(service, intent) }
    }

    fun onStubProviderCreate(provider: ContentProvider): Boolean =
        runCatching { handler?.onProviderCreate(provider) == true }.getOrDefault(false)

    fun onStubProviderQuery(uri: Uri): Cursor? =
        runCatching { handler?.onProviderQuery(uri) }.getOrNull()
}
