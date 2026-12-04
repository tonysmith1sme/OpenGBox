package com.tony.opengbox.core.engine.extension.push

import com.tony.opengbox.core.engine.systemservice.*

/**
 * 推送网关（对应 GBox 的 `:pushservice` 进程）。
 *
 * GBox 的事实（见 docs/02 §2、docs/07 §8）：
 * - Manifests 里有独立进程 `:pushservice`，用途是"华为推送/保活"；
 * - 宿主里初始化了华为 HMS/AGC（`assets/hmsrootcas.bks`、`agconnect-services.json`）；
 * - 它内置的 microG 甚至编进了 `com.huawei.hms`（2,832 类），说明华为通道是它的重要一环。
 *
 * 本项目的定位：**容器里的应用不该被"推送来源"绑死**。所以这里定义一层
 * [PushTransport] 扩展点：
 *
 * - [HmsTransport]：华为 Push Kit（需要 HMS Core + AGC 应用凭据，见 [HmsAvailability]）；
 * - [LoopbackTransport]：本地回环，用于自测与"应用自己拉取"的兜底。
 *
 * 真正的推送 SDK 调用放在 transport 实现里，容器只负责"收到消息 → 变成通知"，
 * 这与 [com.tony.opengbox.core.engine.systemservice.NotificationBridge] 的通知转发链路正好接上。
 */
data class PushMessage(
    val targetPackage: String?,
    val title: String?,
    val body: String?,
    val data: Map<String, String> = emptyMap(),
)

interface PushTransport {
    val id: String

    /** @return 是否成功启动（失败原因写进 [statusNote]） */
    fun start(onMessage: (PushMessage) -> Unit): Boolean

    fun stop()

    val statusNote: String
}

/** 本地回环：不依赖任何外部推送服务，用于验证"消息 → 通知"链路。 */
class LoopbackTransport : PushTransport {
    override val id: String = "loopback"
    override var statusNote: String = "本地回环（仅自测）"
        private set

    private var sink: ((PushMessage) -> Unit)? = null

    override fun start(onMessage: (PushMessage) -> Unit): Boolean {
        sink = onMessage
        return true
    }

    override fun stop() {
        sink = null
    }

    /** 测试/自测用：注入一条消息。 */
    fun emit(message: PushMessage): Boolean {
        val s = sink ?: return false
        s(message)
        return true
    }
}

/**
 * 华为 Push Kit 的可用性判定（纯逻辑，便于单测）。
 *
 * 只有在**同时满足**下面两条时才能接上华为通道：
 * 1. 设备上装了 HMS Core（`com.huawei.hwid`，部分机型是 `com.huawei.hms`）；
 * 2. APK 里带了 AGC 配置（`assets/agconnect-services.json`，由开发者在 AppGallery Connect 注册应用后下载）。
 *
 * 缺任何一条都不要"假装能推"：直接告诉用户缺什么。
 */
object HmsAvailability {

    const val HMS_CORE_PACKAGE = "com.huawei.hwid"
    const val HMS_LEGACY_PACKAGE = "com.huawei.hms"
    const val AGC_ASSET = "agconnect-services.json"

    data class Status(
        val hmsCoreInstalled: Boolean,
        val agcConfigured: Boolean,
        val note: String,
    ) {
        val usable: Boolean get() = hmsCoreInstalled && agcConfigured
    }

    fun check(packageInstalled: (String) -> Boolean, assetExists: () -> Boolean): Status {
        val core = packageInstalled(HMS_CORE_PACKAGE) || packageInstalled(HMS_LEGACY_PACKAGE)
        val agc = assetExists()
        val note = when {
            !core && !agc -> "未检测到 HMS Core，且缺少 AGC 配置（agconnect-services.json）"
            !core -> "未检测到 HMS Core（com.huawei.hwid）"
            !agc -> "缺少 AGC 配置：把 AppGallery Connect 的 agconnect-services.json 放进 assets/"
            else -> "HMS Core 与 AGC 配置就绪，可接入 Push Kit"
        }
        return Status(core, agc, note)
    }
}

/**
 * 华为 Push Kit transport 的占位实现。
 *
 * 说明（必须如实写明）：真正的 Push Kit 调用需要 `com.huawei.hms:push` 这个 SDK 与
 * AppGallery Connect 的应用凭据，二者都不随开源工程分发，所以这里**不做假实现**：
 * 未满足 [HmsAvailability] 时 `start` 直接失败并给出原因；满足时才交给注入的
 * [delegate]（由集成方接 SDK）。
 */
class HmsTransport(
    private val availability: HmsAvailability.Status,
    private val delegate: Delegate? = null,
) : PushTransport {

    interface Delegate {
        fun start(onMessage: (PushMessage) -> Unit): Boolean
        fun stop()
    }

    override val id: String = "hms"

    override var statusNote: String = availability.note
        private set

    override fun start(onMessage: (PushMessage) -> Unit): Boolean {
        if (!availability.usable) {
            statusNote = availability.note
            return false
        }
        val d = delegate ?: run {
            statusNote = "已具备条件，但未接入 Push Kit SDK（见 docs/19）"
            return false
        }
        return runCatching { d.start(onMessage) }
            .onFailure { statusNote = "Push Kit 启动失败：${it.javaClass.simpleName}" }
            .getOrDefault(false)
    }

    override fun stop() {
        runCatching { delegate?.stop() }
    }
}

/** 把收到的推送消息变成 [PushMessage] 列表并分发；通知由调用方（容器）负责落地。 */
class PushGateway(
    private val transports: List<PushTransport>,
    private val onMessage: (PushMessage) -> Unit,
) {

    data class Summary(val started: List<String>, val failed: Map<String, String>)

    private val started = LinkedHashSet<String>()

    fun startAll(): Summary {
        val ok = ArrayList<String>()
        val fail = LinkedHashMap<String, String>()
        transports.forEach { t ->
            val success = runCatching { t.start(onMessage) }.getOrDefault(false)
            if (success) {
                ok += t.id
                started += t.id
            } else {
                fail[t.id] = t.statusNote
            }
        }
        return Summary(ok, fail)
    }

    fun stopAll() {
        transports.forEach { runCatching { it.stop() } }
        started.clear()
    }

    fun activeIds(): Set<String> = started.toSet()
}
