import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestProviderHost.kt'
s = io.open(p, encoding='utf-8').read()

old = '''        log("provider 初始化：成功 ${created.size} / 失败 ${failed.size}")'''
new = '''        log("provider 初始化：成功 ${created.size} / 失败 ${failed.size}")
        probeInstallPaths()'''
assert old in s
s = s.replace(old, new, 1)

anchor = '''    private fun archiveProviders(app: InstalledApp): List<ProviderInfo> = runCatching {'''
probe = '''    /**
     * 探测把 guest provider 挂进 `ActivityThread` 的可用入口。
     *
     * 背景：provider 只是 `newInstance + attachInfo + onCreate` 还不足以让
     * `ContentResolver` 解析到它 —— resolver 走的是
     * `ActivityThread.acquireProvider → IActivityManager.getContentProvider`，
     * 查的是 `ActivityThread.mProviderMap`。GBox 的解法是直接调框架自己的
     * `ActivityThread.installProvider(...)`（`client/k.java:378`）。
     *
     * 这个方法在这个 API 版本上的重载个数/参数类型随版本变化，所以先打印出来，
     * 再据此实现精确调用。
     */
    private fun probeInstallPaths() {
        runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val overloads = at.declaredMethods
                .filter { it.name == "installProvider" }
                .map { m -> m.parameterTypes.joinToString(", ") { it.simpleName } }
            log("ActivityThread.installProvider 重载(" + overloads.size + "): " + overloads.joinToString(" | "))
        }.onFailure { log("installProvider 探测失败：${it.javaClass.simpleName}") }

        runCatching {
            val cp = android.content.ContentProvider::class.java
            val m = cp.declaredMethods.firstOrNull { it.name == "getIContentProvider" }
            log("ContentProvider.getIContentProvider: " + (m?.name ?: "缺失"))
        }.onFailure { log("getIContentProvider 探测失败：${it.javaClass.simpleName}") }

        runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val f = at.declaredFields.firstOrNull { it.name == "mProviderMap" }
            log("ActivityThread.mProviderMap: " + (f?.type?.name ?: "缺失"))
        }.onFailure { log("mProviderMap 探测失败：${it.javaClass.simpleName}") }
    }

''' + anchor
assert anchor in s
s = s.replace(anchor, probe, 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('provider install paths probe added')
