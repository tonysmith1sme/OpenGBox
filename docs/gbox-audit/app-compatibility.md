# 宿主和预置包的兼容逻辑审查

基于 GBox 1.8.4.02 的本机 APK。表格中的代码位置用于复核观察，应用名或预置包的存在不能证明适配已生效。

## 五个 APK 的范围

| 包 | DEX | 类定义 | 清单组件 | 用途线索 |
| --- | ---: | ---: | ---: | --- |
| com.gbox.android | 6 | 37,497 | 1,378 | 容器 SDK、界面、启动和安装控制 |
| com.google.android.gms | 6 | 40,608 | 219 | GMS 服务 |
| com.android.vending.mgc | 1 | 4,133 | 23 | 商店伴侣 |
| com.gbox.android.helper | 13 | 7,293 | 5 | 浏览器、Intent 中转及界面辅助 |
| com.android.vending | 6 | 41,687 | 281 | Play 商店 40.0.13 |

[组件清单](apk-components.json)来自本机 aapt2 直接解析。脚本先核对主包 SHA-256，再逐一核对内嵌 APK 字节。组件数含别名，类定义数含第三方库。进程汇总将进程名末尾的数字归为一组。完整类定义和业务逻辑的手工审计仍在进行。

## 已核对的应用流程

| 触发点 | GBox 观察 | 对 OpenGBox 的影响 |
| --- | --- | --- |
| 启动应用 | `android/activities/LaunchAppActivity.java:561–595` 先检查环境。YouTube 进入 `compact.k.b`，Play 进入 `compact.d.d0` | 不能把所有普通应用都绑定到商店或 Google 服务预热 |
| YouTube、Play 冷启动 | SIMPLE 的 `android/compact/k.java:49–111` 和 `android/compact/d.java:275–343` 先判断条件，再循环检查服务初始化文件。两个循环的间隔均为 200 毫秒，上限 150 次。Play 还区分账户状态 | 这是有条件的等待，上限约 30 秒。尚未在 OpenGBox 插入固定等待。只观察初始化条件，不读取用户凭据 |
| 商店下载状态 | 内嵌 Play 的清单分别声明 DownloadServiceReceiver 和 DownloadServiceBackgroundReceiver，WAKING 动作有普通和 BACKGROUND 两种。两者均未导出，后者指定 :background 进程 | 包内广播需要保留动作、所属实例和目标，不能无条件重写成另一种广播。实际下载安装仍需验证 |
| 通信应用 | `android/compact/j.java:43–82` 根据 WhatsApp 的不同 Activity 区分流程。`android/utils/j.java` 也出现了分享用包名 | 包名与页面名引用不等于后台消息已可用。本机没有完成这些应用的登录或消息测试 |
| 安装与更新 | `android/components/f.java:17,159–221,1088–1122` 和 `android/model/GpUpdateInfo.java:7–14` 按版本、来源、是否已安装和目标区分决策。存在从配置获取规则的路径 | [内置表](install-rule-index.tsv)的 47 个包都是阈值 0、类型 2。该分支要求目标版本高于阈值、已有安装且来源标记为 false。仅有包名无法确定最终决策，未对 OpenGBox 用户自动禁用这些包的更新 |

## 复核命令

[宿主与 Helper 文件索引](app-source-index.tsv)覆盖主包 com/gbox 的 1,299 个文件和 Helper 的 com/gbox、com/vmos 共 86 个文件。SDK 另有 [1,021 个文件](source-inventory.json)。[包名扫描范围](package-scan.tsv)和[代码引用](package-references.tsv)区分常量声明、精确字符串、符号引用及带包名前缀的限定名，保留可跳转的源文件和行号。注释、反编译结果、资源、运行时下载的配置和反射均可能造成误差。没有匹配的包仍可能受通用逻辑影响。

在仓库根目录执行以下命令，要求 Node、Python、Android Build Tools 36.0.0 以及原先的 JADX 和 apktool 输出。

```powershell
py tools/audit/index_apks.py --check
node tools/audit/index_app_sources.cjs --check
node tools/audit/index_jadx_gaps.cjs --app --check --recovered
node tools/audit/index_jadx_gaps.cjs --check --recovered
```

去掉前两个命令的 `--check` 会重新生成对应的清单。补充方法输出仅保存在本机，生成过程见[反编译说明](decompilation.md)。
