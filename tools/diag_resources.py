import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\client\GuestAppInstance.kt'
s = io.open(p, encoding='utf-8').read()

old_call = '        val resources = buildResources(apks, host)'
new_call = '        val resources = buildResources(apks, host, log)'
assert old_call in s
s = s.replace(old_call, new_call, 1)

old = '''    /** 多 APK 的资源合并：base + 每个 split 都要 addAssetPath。 */
    private fun buildResources(apks: List<File>, host: Context): Resources {
        val am = AssetManager::class.java.getDeclaredConstructor().newInstance()
        val addAssetPath = AssetManager::class.java.getMethod("addAssetPath", String::class.java)
        apks.forEach { addAssetPath.invoke(am, it.absolutePath) }
        return Resources(am, host.resources.displayMetrics, host.resources.configuration)
    }'''
new = '''    /**
     * 多 APK 的资源合并：base + 每个 split 都要 addAssetPath。
     *
     * `addAssetPath` 返回的 cookie 是唯一能确认"这个 APK 的资源表真的被挂上了"的证据，
     * 返回 0 就是失败（随后 guest 里任何 `R.xxx` 都会变成
     * `Resources$NotFoundException`，栈里只会看到 AppCompat 之类的库代码）。
     */
    private fun buildResources(apks: List<File>, host: Context, log: (String) -> Unit): Resources {
        val am = AssetManager::class.java.getDeclaredConstructor().newInstance()
        val addAssetPath = AssetManager::class.java.getMethod("addAssetPath", String::class.java)
        apks.forEach { f ->
            val cookie = runCatching { addAssetPath.invoke(am, f.absolutePath) as? Int }.getOrNull()
            log("资源路径：${f.name} cookie=$cookie${if (cookie == 0) "（失败）" else ""}")
        }
        val res = Resources(am, host.resources.displayMetrics, host.resources.configuration)
        // 探针：AppCompat 的 checkVectorDrawableSetup 会取 R.drawable.abc_vector_test = 0x7f080083
        val probe = runCatching { res.getResourceEntryName(0x7f080083) }
            .getOrElse { "缺失(${it.javaClass.simpleName})" }
        log("资源探针 0x7f080083 → $probe")
        return res
    }'''
assert old in s, 'buildResources 未找到'
s = s.replace(old, new, 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('buildResources diagnostics added')
