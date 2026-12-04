package com.tony.opengbox.core.store

import android.content.Context
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.installer.ApkInspector
import com.tony.opengbox.core.installer.InstallOutcome
import com.tony.opengbox.core.storage.AppRegistry
import com.tony.opengbox.core.storage.ContainerPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** 商店管线的门面：取目录 → 规划 → 下载 → 装进容器。 */
class StoreManager(
    private val context: Context,
    private val paths: ContainerPaths,
    private val registry: AppRegistry,
    inspector: ApkInspector,
    private val settings: StoreSettings,
    private val log: (String) -> Unit = {},
) {

    private val pipeline = DownloadPipeline(log)
    private val installer = StoreInstaller(context, paths, registry, inspector)

    data class Progress(val stage: String, val percent: Int = 0, val bytes: Long = 0, val total: Long = 0)

    /** 当前生效的目录（用户配置的 URL 优先，其次 assets 内置样例）。 */
    fun catalogSource(): String =
        settings.catalogUrl.takeIf { it.isNotBlank() } ?: BUILTIN_ASSET

    suspend fun fetchCatalog(): kotlin.Result<StoreCatalog.Catalog> = withContext(Dispatchers.IO) {
        runCatching {
            val source = catalogSource()
            val json = if (source == BUILTIN_ASSET) {
                context.assets.open(BUILTIN_ASSET).bufferedReader().use { it.readText() }
            } else {
                val conn = (URL(source).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "OpenGBox")
                }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                conn.disconnect()
                if (code !in 200..299) error("目录 HTTP $code：${body.take(160)}")
                body
            }
            StoreCatalog.parse(json)
        }
    }

    /**
     * 下载并安装一个目录项。
     *
     * @param onProgress 分阶段进度（下载按字节，安装按文件数）
     */
    suspend fun install(
        app: StoreApp,
        onProgress: (Progress) -> Unit = {},
    ): InstallOutcome = withContext(Dispatchers.IO) {
        val plan = StorePlanner.plan(app)
        val stage = File(context.cacheDir, "store/${app.packageName}").apply { mkdirs() }

        for ((index, item) in plan.withIndex()) {
            onProgress(Progress("下载 ${item.targetName}", (index * 100) / plan.size))
            val result = pipeline.download(item, stage) { done, total ->
                val part = ((index * 100) + (if (total > 0) (done * 100 / total).toInt() else 0)) / plan.size
                onProgress(Progress("下载 ${item.targetName}", part, done, total))
            }
            if (result.isFailure) {
                val reason = result.exceptionOrNull()?.message ?: "下载失败"
                log("下载失败：${item.targetName} $reason")
                return@withContext InstallOutcome.Failure("下载失败：$reason")
            }
        }

        fun pick(kind: FileKind): List<File> = plan
            .filter { it.kind == kind }
            .map { File(stage, it.targetName) }
            .filter { it.isFile }

        val base = pick(FileKind.BASE).firstOrNull()
            ?: return@withContext InstallOutcome.Failure("目录里没有 base.apk")

        onProgress(Progress("安装到容器", 95))
        val outcome = installer.install(
            StoreInstaller.Payload(
                app = app,
                base = base,
                splits = pick(FileKind.SPLIT),
                obb = pick(FileKind.OBB),
            ),
        )
        onProgress(Progress("完成", 100))
        stage.deleteRecursively()
        outcome
    }

    /**
     * 检查更新：拿目录里的版本与容器登记表比较（多开以 1 号实例为准）。
     */
    suspend fun checkUpdates(catalog: List<StoreApp>): kotlin.Result<List<UpdateItem>> =
        withContext(Dispatchers.IO) {
            runCatching { UpdateChecker.plan(catalog, registry.list()) }
        }

    companion object {
        const val BUILTIN_ASSET = "store/catalog.json"

        fun of(context: Context): StoreManager {
            val engine = ContainerEngine.get(context)
            return StoreManager(
                context = context.applicationContext,
                paths = engine.paths,
                registry = engine.registry,
                inspector = ApkInspector(context.applicationContext),
                settings = StoreSettings(context.applicationContext),
                log = { android.util.Log.i("OpenGBoxTrace", "store: $it") },
            )
        }
    }
}

/** 商店配置：目录地址（留空则用内置样例目录）。 */
class StoreSettings(context: Context) {

    private val sp = context.getSharedPreferences("opengbox_store", Context.MODE_PRIVATE)

    /** `https://…/catalog.json` 或 `file:///…/catalog.json`；留空 = 内置样例。 */
    var catalogUrl: String
        get() = sp.getString("catalog_url", "").orEmpty()
        set(value) = sp.edit().putString("catalog_url", value.trim()).apply()
}
