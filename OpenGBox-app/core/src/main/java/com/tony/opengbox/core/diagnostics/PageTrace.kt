package com.tony.opengbox.core.diagnostics

import com.tony.opengbox.core.engine.proxy.LoginActivityProcess
import com.tony.opengbox.core.engine.proxy.SlotProcesses
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/**
 * 最近一次商店入口和登录页分别留一条记录。进程被终止时可能没有异常堆栈，
 * 因此只描述已到达的阶段。文件中不保存 Intent、URL、界面文字或异常消息。
 */
internal class PageTrace private constructor(private val file: File) {
    enum class Page(val key: String, val label: String) {
        STORE("store", "Play 商店入口"), LOGIN("login", "microG 登录页");

        companion object {
            fun identify(pkg: String, activity: String): Page? = when {
                LoginActivityProcess.matches(pkg, activity) -> LOGIN
                pkg == "com.android.vending" && activity == "com.google.android.finsky.activities.MainActivity" -> STORE
                else -> null
            }
        }
    }

    enum class Stage(val label: String) {
        PROXY("进入代理页"), APP("应用就绪"), CREATE("开始创建"), CREATED("创建完成"),
        WINDOW("接入宿主窗口"), RESUME("开始恢复"), RESUMED("完成 onPostResume"),
        DRAW("进入首帧绘制"), BACK("收到返回操作"), FINISH("应用请求关闭"),
        FORWARD("已请求跳转并关闭"), DESTROY("代理页销毁"), ERROR("页面回调异常")
    }

    private val seen = mutableSetOf<Stage>()

    @Synchronized
    fun mark(stage: Stage) {
        if (!seen.add(stage)) return
        // 不带 CREATE。清除记录或再次打开后，旧页面的延迟回调不能恢复旧文件。
        runCatching { Files.write(file.toPath(), (stage.name + "\n").toByteArray(), StandardOpenOption.APPEND) }
    }

    companion object {
        fun begin(dir: File?, page: Page, version: Long, slot: Int, api: Int): PageTrace? {
            if (dir == null || slot !in 0..SlotProcesses.COUNT) return null
            return runCatching {
                dir.mkdirs()
                val older = files(dir, page)
                val file = File.createTempFile(page.key + "-", ".trace", dir)
                file.writeText("${System.currentTimeMillis()} $version $slot $api\n")
                older.forEach { it.delete() }
                PageTrace(file).also { it.mark(Stage.PROXY) }
            }.getOrNull()
        }

        private fun files(dir: File, page: Page) = dir.listFiles { file ->
            file.isFile && file.name.startsWith(page.key + "-") && file.name.endsWith(".trace")
        }.orEmpty()

        fun recent(dir: File?): List<CrashReporter.Page> {
            if (dir == null) return emptyList()
            return Page.entries.mapNotNull { page ->
                runCatching {
                    val file = files(dir, page).maxByOrNull { it.lastModified() } ?: return@runCatching null
                    if (file.length() !in 1..2048) return@runCatching null
                    val lines = file.readLines()
                    val (time, version, slot, api) = lines.first().split(' ').map(String::toLong)
                    val process = if (slot == 0L) "主进程" else ":g$slot"
                    val steps = lines.drop(1).mapNotNull { value -> Stage.entries.find { it.name == value } }
                    if (steps.isEmpty()) return@runCatching null
                    CrashReporter.Page(
                        time, page.label, "版本码 $version · API $api · $process\n" +
                            steps.joinToString(" → ") { it.label },
                    )
                }.getOrNull()
            }.sortedByDescending { it.time }
        }
    }
}
