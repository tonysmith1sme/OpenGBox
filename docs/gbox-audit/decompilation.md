# 反编译缺失方法定位

分析对象为 GBox 1.8.4.02 的 `com.vlite.sdk`。原始 JADX 清单有 1,021 个 Java 文件，其中 95 个文件含有 196 个 `Method not decompiled` 占位。下面两个索引可以从占位位置跳到本地的补充输出。

| 索引 | 如何核查 |
|---|---|
| [jadx-gap-index.json](jadx-gap-index.json) | 用 `source` 和 `javaLine` 找原占位。从本地 `.analysis/apktool/<file>` 的 `start` 至 `end` 核对确切类、方法名、参数和返回类型。行号从 1 开始，两端均包含。SHA-256 对该段按 LF 拼接，不含尾部换行。 |
| [jadx-recovery.tsv](jadx-recovery.tsv) | 用 `descriptor` 匹配字节码方法。在 `.analysis/jadx-<mode>/<source>` 跳到 `line` 查看声明及主体。 |

196 条均找到完整 Smali 方法区间。补充输出中 174 条可看 SIMPLE 的标签和分支，其余 22 条需读 FALLBACK 指令。判定标准为匹配声明、方法体边界、无原占位及无方法内的 JADX ERROR。反编译器仍会报告类型和优化警告。异常处理、跳转目标与参数含义要回到 Smali 核对，不能把这一计数当作已验证的行为或可编译源码。清单的人工审阅状态独立记录。

## 本地复核

在仓库根目录使用 Node、JDK 17、JADX 1.5.7。保留本地原始 APK、`.analysis/jadx/sources` 和 `.analysis/apktool/smali_classes4`。脚本校验 APK 和清单内源文件的 SHA-256。原始输出及补充结果均留在本机。

```powershell
node tools/audit/index_jadx_gaps.cjs --check --targets
if ($LASTEXITCODE) { throw 'Original index mismatch' }
foreach ($mode in 'SIMPLE','FALLBACK') {
    java -Xmx512m -XX:+UseSerialGC '-Dfile.encoding=UTF-8' -cp .tools/jadx/lib/jadx-1.5.7-all.jar tools/audit/RecoverSdkMethods.java $mode
    if ($LASTEXITCODE) { throw "JADX failed in $mode" }
}
node tools/audit/index_jadx_gaps.cjs --check --recovered
if ($LASTEXITCODE) { throw 'Recovery index mismatch' }
```

需要重新生成索引时才去掉 `--check`。辅助 APK、原生代码、资源、动态配置及无占位但控制流可能失真的方法不在该统计内。

## 主应用的补充结果

[宿主与预置包审阅](app-compatibility.md)扩展到同一 APK 的 `com.gbox` 命名空间。30 个宿主文件中的 40 个占位全部匹配原始字节码，涉及前三个 DEX。39 个可看 SIMPLE，`android/download/core/a.java` 的一项需读 FALLBACK。与 SDK 合计 236 个位置，其中 213 个 SIMPLE、23 个 FALLBACK。JADX 的未知继承关系等类型警告仍然存在。

[宿主字节码索引](jadx-app-gap-index.json)使用原始二进制类名。3 个 Kotlin 适配器的桥接方法须经 Smali 调用目标及参数核对。将其作为独立类重跑后，[宿主补充输出索引](jadx-app-recovery.tsv)的 `output` 字段可直接定位 `.analysis/jadx-app-<mode>/` 下的对应文件。

```powershell
node tools/audit/index_app_sources.cjs --check
if ($LASTEXITCODE) { throw 'App sources mismatch' }
node tools/audit/index_jadx_gaps.cjs --app --check --targets
if ($LASTEXITCODE) { throw 'App index mismatch' }
foreach ($mode in 'SIMPLE','FALLBACK') {
    java -Xmx512m -XX:+UseSerialGC '-Dfile.encoding=UTF-8' -cp .tools/jadx/lib/jadx-1.5.7-all.jar tools/audit/RecoverSdkMethods.java $mode --app
    if ($LASTEXITCODE) { throw "JADX failed in $mode" }
}
node tools/audit/index_jadx_gaps.cjs --app --check --recovered
```
