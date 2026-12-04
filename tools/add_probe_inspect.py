import io

p = r'E:\OpenGBox\OpenGBox-app\app\src\main\java\com\tony\opengbox\ProbeActivity.kt'
s = io.open(p, encoding='utf-8').read()

old = '''        if (intent?.getStringExtra("probe.apkmirror") != null) {
            runApkMirrorProbe()
            return
        }'''
new = '''        if (intent?.getStringExtra("probe.apkmirror") != null) {
            runApkMirrorProbe()
            return
        }
        // 安装包解析验证（含容器格式）：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.inspect /data/local/tmp/x.xapk
        val inspectPath = intent?.getStringExtra("probe.inspect")
        if (!inspectPath.isNullOrEmpty()) {
            runInspect(inspectPath)
            return
        }'''
assert old in s
s = s.replace(old, new, 1)

anchor = '''    /** 把指定 APK 导入容器（供 device_verify / 手工 adb 触发）。 */'''
impl = '''    /**
     * 只解析不安装：把一个文件交给 ApkInspector，打印"体检报告"。
     *
     * 用来验证容器格式（.apks / .xapk / .apkm / .apkx）在**解析层**也被支持，
     * 而不只是安装路径。
     */
    private fun runInspect(path: String) {
        Thread {
            val file = java.io.File(path)
            val result = runCatching {
                com.tony.opengbox.core.ContainerEngine.get(this@ProbeActivity)
                    .inspector.inspect(file)
            }
            val text = when (val r = result.getOrNull()) {
                is com.tony.opengbox.core.installer.InspectResult.Ok ->
                    "OK pkg=${r.info.packageName} version=${r.info.versionName}(${r.info.versionCode}) " +
                        "minSdk=${r.info.minSdk} targetSdk=${r.info.targetSdk} abi=${r.info.abi} " +
                        "size=${r.info.sizeBytes} icon=${r.info.icon != null} " +
                        "sig=${r.info.signatures.size} launch=${r.info.launchComponent}"

                is com.tony.opengbox.core.installer.InspectResult.Error ->
                    "ERROR ${r.reason}"

                null -> "EXCEPTION ${result.exceptionOrNull()?.javaClass?.simpleName}"
            }
            com.tony.opengbox.core.engine.logger.Logger.i(
                "probe.inspect ${file.name} (${file.length()} bytes): $text",
            )
            runOnUiThread { finish() }
        }.start()
    }

''' + anchor
assert anchor in s
s = s.replace(anchor, impl, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('probe.inspect added')
