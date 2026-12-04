import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\installer\AppInstaller.kt'
s = io.open(P, encoding='utf-8').read()

# ---------- 1) installFile：先按容器试解包 ----------
old = '''    suspend fun installFile(apk: File, userId: Int = ContainerPaths.DEFAULT_USER_ID): InstallOutcome =
        withContext(Dispatchers.IO) {
            when (val r = inspector.inspect(apk)) {
                is InspectResult.Error -> InstallOutcome.Failure(r.reason)
                is InspectResult.Ok -> commit(r.info, apk, userId)
            }
        }'''
new = '''    /**
     * 安装一个文件。
     *
     * 输入可能是单个 APK，也可能是容器（`.apks` / `.xapk` / `.apkm` / `.apkx`，
     * 甚至被改名的 ZIP）。容器先交给 [BundleExtractor] 解出 base + split，
     * 再按普通安装提交 —— split 必须一起进容器，否则 App Bundle 应用缺资源会闪退。
     */
    suspend fun installFile(apk: File, userId: Int = ContainerPaths.DEFAULT_USER_ID): InstallOutcome =
        withContext(Dispatchers.IO) {
            val workDir = File(paths.stagingDir(context), "bundle-${System.currentTimeMillis()}")
            val bundle = runCatching {
                BundleExtractor(context).extractIfContainer(apk, workDir)
            }.getOrElse { t ->
                workDir.deleteRecursively()
                return@withContext InstallOutcome.Failure(
                    "解包失败：${t.message ?: t.javaClass.simpleName}",
                )
            }

            try {
                if (bundle != null) {
                    val label = bundle.kind.label
                    when (val r = inspector.inspect(bundle.base)) {
                        is InspectResult.Error -> InstallOutcome.Failure("[$label] ${r.reason}")
                        is InspectResult.Ok -> commit(
                            info = r.info,
                            apk = bundle.base,
                            splits = bundle.splits,
                            userId = userId,
                            sourceLabel = label,
                        )
                    }
                } else {
                    when (val r = inspector.inspect(apk)) {
                        is InspectResult.Error -> InstallOutcome.Failure(r.reason)
                        is InspectResult.Ok -> commit(r.info, apk, userId = userId)
                    }
                }
            } finally {
                if (bundle != null) bundle.cleanup() else workDir.deleteRecursively()
            }
        }'''
assert old in s, 'installFile 未找到'
s = s.replace(old, new, 1)

# ---------- 2) commit：接收 splits 并落盘 ----------
old2 = '''    private fun commit(info: ApkInfo, apk: File, userId: Int, instanceId: Int = 1): InstallOutcome {'''
new2 = '''    private fun commit(
        info: ApkInfo,
        apk: File,
        splits: List<File> = emptyList(),
        userId: Int,
        instanceId: Int = 1,
        sourceLabel: String? = null,
    ): InstallOutcome {'''
assert old2 in s
s = s.replace(old2, new2, 1)

old3 = '''            val iconPath = info.icon?.let { bmp -> saveIcon(bmp, iconFile) }'''
new3 = '''            // split APK 落到包目录；重装时先清掉上一份，避免残留旧配置
            pkgDir.listFiles { f ->
                f.isFile && f.name.startsWith("split-") && f.name.endsWith(".apk")
            }?.forEach { runCatching { it.delete() } }

            val splitPaths = ArrayList<String>(splits.size)
            splits.filter { it.isFile }.forEachIndexed { index, file ->
                val splitTarget = File(pkgDir, "split-$index.apk")
                runCatching { file.copyTo(splitTarget, overwrite = true) }
                    .onSuccess { splitPaths += splitTarget.absolutePath }
            }

            val iconPath = info.icon?.let { bmp -> saveIcon(bmp, iconFile) }'''
assert old3 in s
s = s.replace(old3, new3, 1)

old4 = '''                sizeBytes = info.sizeBytes,
                instanceId = instanceId,
            )'''
new4 = '''                sizeBytes = info.sizeBytes,
                splits = splitPaths,
                instanceId = instanceId,
            )'''
assert old4 in s
s = s.replace(old4, new4, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('AppInstaller: 容器解包 + split 落盘已接入')
