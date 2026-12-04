import io

# ---------- 1) BundleExtractor：同时提取 OBB ----------
P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\installer\BundleExtractor.kt'
s = io.open(P, encoding='utf-8').read()

s = s.replace('''    data class Bundle(
        val base: File,
        val splits: List<File>,
        val kind: Kind,
        val packageName: String,
        val workDir: File,
        val splitNames: List<String> = emptyList(),
    ) {''', '''    data class Bundle(
        val base: File,
        val splits: List<File>,
        val kind: Kind,
        val packageName: String,
        val workDir: File,
        val splitNames: List<String> = emptyList(),
        /** `.xapk` 常带游戏数据包（`Android/obb/<pkg>/*.obb`）。 */
        val obb: List<File> = emptyList(),
    ) {''', 1)

old = '''        val entries = runCatching {
            ZipFile(file).use { zip ->
                zip.entries().asSequence()
                    .filter { !it.isDirectory && it.name.endsWith(".apk", ignoreCase = true) }
                    .map { it.name }
                    .toList()
            }
        }.getOrNull().orEmpty()

        // 普通 APK 内部没有 apk 条目 → 不是容器
        if (entries.isEmpty()) return@runCatching null'''
new = '''        val entries = ArrayList<String>()
        val obbEntries = ArrayList<String>()
        runCatching {
            ZipFile(file).use { zip ->
                zip.entries().asSequence().filter { !it.isDirectory }.forEach { e ->
                    when {
                        e.name.endsWith(".apk", ignoreCase = true) -> entries += e.name
                        e.name.endsWith(".obb", ignoreCase = true) -> obbEntries += e.name
                    }
                }
            }
        }

        // 普通 APK 内部没有 apk 条目 → 不是容器
        if (entries.isEmpty()) return@runCatching null'''
assert old in s
s = s.replace(old, new, 1)

old2 = '''                extracted += Extracted(entryName = name, file = target, info = archiveInfo(target))
            }
        }'''
new2 = '''                extracted += Extracted(entryName = name, file = target, info = archiveInfo(target))
            }

            // OBB 与 APK 分开存放：安装时它们不去包目录，而是进容器的 external/obb
            obbEntries.forEach { name ->
                // OBB 与 APK 扩展名不同，直接用原名即可，安装时也按原名落盘
                val safeName = name.substringAfterLast('/')
                val target = File(workDir, safeName)
                zip.getInputStream(zip.getEntry(name)).use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                obbFiles += target
            }
        }'''
assert old2 in s
s = s.replace(old2, new2, 1)

# 声明 obbFiles 列表
s = s.replace('''        workDir.mkdirs()
        val extracted = ArrayList<Extracted>(entries.size)''',
              '''        workDir.mkdirs()
        val extracted = ArrayList<Extracted>(entries.size)
        val obbFiles = ArrayList<File>(obbEntries.size)''', 1)

s = s.replace('''            workDir = workDir,
            splitNames = splitNames,
        )''', '''            workDir = workDir,
            splitNames = splitNames,
            obb = obbFiles,
        )''', 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('BundleExtractor: OBB 提取已加入')

# ---------- 2) AppInstaller：把 OBB 落到容器 external/obb ----------
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\installer\AppInstaller.kt'
s2 = io.open(P2, encoding='utf-8').read()

old3 = '''                        is InspectResult.Ok -> commit(
                            info = r.info,
                            apk = bundle.base,
                            splits = bundle.splits,
                            userId = userId,
                            sourceLabel = label,
                        )'''
new3 = '''                        is InspectResult.Ok -> commit(
                            info = r.info,
                            apk = bundle.base,
                            splits = bundle.splits,
                            obb = bundle.obb,
                            userId = userId,
                            sourceLabel = label,
                        )'''
assert old3 in s2
s2 = s2.replace(old3, new3, 1)

old4 = '''        splits: List<File> = emptyList(),
        userId: Int,
        instanceId: Int = 1,
        sourceLabel: String? = null,
    ): InstallOutcome {'''
new4 = '''        splits: List<File> = emptyList(),
        obb: List<File> = emptyList(),
        userId: Int,
        instanceId: Int = 1,
        sourceLabel: String? = null,
    ): InstallOutcome {'''
assert old4 in s2
s2 = s2.replace(old4, new4, 1)

old5 = '''            val iconPath = info.icon?.let { bmp -> saveIcon(bmp, iconFile) }'''
new5 = '''            // OBB 不走包目录：guest 读 Android/obb/<pkg>/ 时被路径规则映射到
            // dataDir/external/obb，所以直接放那里
            if (obb.isNotEmpty()) {
                val obbDir = File(paths.dataDir(userId, info.packageName, instanceId), "external/obb")
                if (obbDir.mkdirs() || obbDir.isDirectory) {
                    obbDir.listFiles { f -> f.name.endsWith(".obb") }?.forEach { runCatching { it.delete() } }
                    obb.filter { it.isFile }.forEach { file ->
                        runCatching { file.copyTo(File(obbDir, file.name), overwrite = true) }
                    }
                }
            }

            val iconPath = info.icon?.let { bmp -> saveIcon(bmp, iconFile) }'''
assert old5 in s2
s2 = s2.replace(old5, new5, 1)

io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('AppInstaller: OBB 落盘已加入')
