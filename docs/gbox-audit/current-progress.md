# OpenGBox 容器工作交接

需要继续检查 GBox 源文件时，请从[反编译进度与待办](../反编译进度与待办.md)开始。本文记录 OpenGBox 的实现、关键提交和复测方法。

## 0.1.5 正式版本

[0.1.5](https://github.com/tonysmith1sme/OpenGBox/releases/tag/v0.1.5) 将下述修复纳入标签源码、调试包和正式包，内部版本号从 5 升至 6。0.1.4 首发包与后续同版本修复包共用版本号，排查旧反馈时仍需核对文件摘要。后续设备验证应记录 OpenGBox 版本、Play 商店版本、系统和退出时间。

## 0.1.5 本地兼容修订

这次修订仅在本地构建。公开版和本地包同为 0.1.5（6）。最终覆盖包 `OpenGBox-0.1.5-play-login-fix-signed.apk` 的 SHA-256 为 `3cf16d15955e524f92889cf316c38db287f578d29c8364e244155c4dda399722`。本地包在「设置 → 容器引擎 → 崩溃记录」中显示商店和登录页的启动步骤。

2026-12-19 离线构建通过 417 项 JVM 测试，已编译 Android 测试源码及 Debug、Release 包。正式密钥签名后通过 APK v2、v3 和对齐校验，证书与公开版一致。宿主的 105 个 Provider 地址及权限声明均未变化。未连接模拟器或真机，两处退出问题都需要运行记录才能确认。

| 公开版用户反馈 | 可确认的范围 | 本地修订待验证 |
| --- | --- | --- |
| HarmonyOS NEXT 卓易通 | 录屏里两次打开 Play 商店后，黑屏约两秒，随后回到 OpenGBox 首页。microG 自检可见的签名项已勾选 | 确认是否到达商店首帧、是否发起跳转、进程有无异常退出 |
| Android 手机 | 可进入登录页，填写邮箱点「下一步」后系统提示 OpenGBox 屡次停止运行。microG 的系统支持和服务签名项未勾选 | 确认提交后的页面切换、登录页进程及异常类型。不能据自检推定崩溃原因 |

两端均显示 Play 商店 52.2.25-29 [0] [PR] 945188457 和 microG 0.3.18.252432-hw。本机商店 40.0.13 和 54.7.11 样本的入口继承链都实现了 `onPostResume`，未取得录屏版本的异常堆栈。

- 首页按桌面启动语义传递 `MAIN` 和 `LAUNCHER`。商店和 microG 登录页直接使用代理页的视图树。取消延时创建的独立窗口，避免窗口失败后没有画面。恢复和暂停经 Instrumentation 分发，补充 `onPostResume`。
- 本地华为版 microG 样本的清单中，`org.microg.gms.auth.login.LoginActivity` 使用 `:ui` 进程。账号设置、应用内跳转和显式延迟请求按[当前安装包的声明](../../OpenGBox-app/core/src/main/java/com/tony/opengbox/core/engine/proxy/LoginActivityProcess.kt)分配进程，接收端复核用户、实例、安装标识和进程。Android 9 及以上沿用容器已有的 WebView 独立数据目录机制。若版本声明使用主进程，则保留主进程配置。
- 两种页面各保留最近一次启动步骤。进入首帧绘制只说明执行到了绘制前回调。销毁可能来自正常返回，应同时核对系统退出记录和未捕获异常。反馈时只需版本、时间、步骤和异常类型及栈帧，请遮盖账号及网页信息。
- 组件页将安装登记的签名证书与[官方华为版](https://github.com/microg/GmsCore/releases/tag/v0.3.18.252432)证书比对。该结果只用于识别安装来源，microG 自检还涉及[系统支持](https://github.com/microg/GmsCore/wiki/Prerequisites)。本次没有更改系统签名策略或自检结果。本地样本的文件摘要与官方发布记录一致，手机上实际安装的 APK 仍未核验。

## Play 商店启动

以下为 0.1.4 首次发布后的用户反馈和修复。2026-12-19（北京时间）已在 [GitHub Release](https://github.com/tonysmith1sme/OpenGBox/releases/tag/v0.1.4) 原链接替换签名 APK，并更新校验文件及发布说明。版本号仍为 0.1.4，内部版本号为 5。标签 `fb81f2e`、Debug 和未签名包保留首次发布时的内容。

重新下载的签名包 SHA-256 为 `4ac70036f84c064ad9d44d27adfc36a6e41a6a7ab723bab00233c4eb91abbaab`，v2、v3 签名通过验证，证书与首次发布一致。区分同名安装包时请核对[校验文件](https://github.com/tonysmith1sme/OpenGBox/releases/download/v0.1.4/SHA256SUMS.txt)。

| 环境 | 已有证据 | 仍需确认 |
| --- | --- | --- |
| HarmonyOS 4.2，已有 GMS | 用户截图的宿主 R8 编号与 0.1.4 一致。三个 Google Provider 和六个商店 Provider 初始化成功。商店进入 `onCreate` 后，`Duration.between` 对空对象调用 `Temporal.until` | 商店的准确版本、修复后冷启动和页面恢复的结果 |
| HarmonyOS NEXT 卓易通 | 用户能进入 OpenGBox，打开 Play 时直接退出 | 退出的进程、时间、原因及对应堆栈。没有证据表明与第一行属于同一异常 |

**调用链**　0.1.4 映射中的 `lh0` 是 [GuestActivityHost](../../OpenGBox-app/core/src/main/java/com/tony/opengbox/core/engine/server/virtualservice/GuestActivityHost.kt)。旧实现反射调用页面的 `onCreate`，漏掉了 Android 在 `performCreate` 内分发的创建前后回调。截图中的 `onCreate`、耗时计算、`Duration.between` 三帧分别位于第 39、13、3 行。

本机 Play 商店 54.7.11-31（85471130）样本的 `sbk.onActivityPreCreated` 把当前时间写入页面的 `Instant` 字段。`zzzi.onCreate` 第 39 行调用 `alok.J`，随后 `awnf.h` 第 13 行将该字段作为 `Duration.between` 的首参。后者第 3 行对首参调用 `until`。跳过创建前回调会让初值保持为空。样本与用户截图的混淆名和构建编号不同，这条路径用于解释相同的空指针机制。旧样本 40.0.13 的对应回调只处理启动 Intent。

**工作区改动**　[页面启动](../../OpenGBox-app/core/src/main/java/com/tony/opengbox/core/engine/server/virtualservice/GuestActivityLaunch.kt)复用 attach 时的 Instrumentation，通过 `callActivityOnCreate` 让框架分发回调，并按顺序传递原状态。创建失败时不通过反射重试。商店内部字段、时间值和 microG 自检结果均保持原样。

**诊断**　「设置 → 容器引擎 → 崩溃记录」单列最近一次容器页面启动失败，保留时间、包名、异常类和前三帧，省略异常正文。Android 11 及以上还会尝试读取系统保存的 OpenGBox 进程退出摘要。按时间核对，槽位会被复用。空记录不能排除崩溃。

**组件页**　截图中可见 microG Services 0.3.18.252432-hw。microG 的系统签名支持和服务签名检查未通过，需要单独分析。Play 商店与标准 microG Companion 共用 `com.android.vending`，组件页按容器登记区分，避免引导用户用 Companion 覆盖 Play。安装状态不能证明签名校验通过。

**离线验证**　工作区通过 397 项 JVM 测试（core 396 项，app 1 项），包括[启动顺序和失败处理](../../OpenGBox-app/core/src/test/java/com/tony/opengbox/core/GuestActivityLaunchTest.kt)、[退出记录](../../OpenGBox-app/core/src/test/java/com/tony/opengbox/core/CrashStoreTest.kt)和[商店识别](../../OpenGBox-app/core/src/test/java/com/tony/opengbox/core/BundledPresetTest.kt)。Debug 与 R8 Release 的 DEX 均保留框架创建入口，宿主各有 105 个 Provider 名称。两种 ARM 包已排除不使用的 x86_64 后端，消除了 32 位移位警告。没有证据将该警告与卓易通退出关联。Android 测试源码只做了编译，尚未验证设备运行结果。

## 0.1.4 安装兼容性

从宿主清单移除了与 GSF、GMS 重名的三个 Provider。容器内安装的 Google 服务继续使用原组件名称。修复范围和设备待办见[华为安装问题](../反编译进度与待办.md#华为安装问题)。

本版通过 387 项 JVM 单元测试，含 4 项新增的 Provider 归属检查。打包流程会对最终 APK 执行[名称检查](../../tools/check_apk_providers.py)。本版没有运行模拟器或真机测试。

## 0.1.3 实现记录

以下记录的基线为 `44df111`，提交编号对应 `v0.1.3` 发布标签的历史。

## 当前可以确认的范围

- 对照样本为 GBox 1.8.4.02。按主 APK 和四个内嵌 APK 分开建立 [DEX 与清单统计](apk-components.json)。[反编译说明](decompilation.md)记录 236 处 JADX 方法缺口与相应的 Smali 位置，其中 213 处有 SIMPLE 输出，23 处仅有 FALLBACK 表示。恢复代码结构后仍要逐条验证语义。
- 文件索引包括 1,021 个容器 SDK 文件、1,299 个宿主文件和 86 个 Helper 文件。[SDK 清单](source-inventory.json)里 172 个文件标记为已审查且仍有未决项，其中 137 个文件有单独笔记，另有 35 个仅有历史状态。服务端 27 个 Binder 接口的 320 个声明已经与 Smali 双向匹配，见[服务统计](binder-summary.json)。详情见[宿主与预置包适配](app-compatibility.md)。本机 APK 和反编译代码不进入提交。
- 运行环境为 `127.0.0.1:5555` 的 Android 15 模拟器，API 35、x86_64、用户 0。调试应用为 `com.tony.opengbox`。游戏到达 Start game，小红书到达登录选择页，Play 打开搜索结果并显示小红书已安装。进入页面不能验证登录、支付、游戏存档、推送或商店下载安装。
- 当前实现独立复现已确认的 Android 容器行为。尚无完整等价性的证据。自动化使用自有探针和临时签名的无代码分包，实际应用另作只读组件检查和启动观察。

## 已实现的主要流程

| 入口 | 实现与检查点 | 可追溯提交 |
| --- | --- | --- |
| [安装与更新](guest-installation.md) | 会话写入、提交封存、证书校验、原子替换和回滚。主包与功能分包共同提供组件，增删后原 PackageManager 可见新值 | `2399871`、`f8037e6`、`8a6f536`、`8e2d881`、`f5fcee3` |
| [进程与服务](service-instance-routing.md) | 用户、实例、进程名分配持久槽位。绑定按连接释放，跨实例独立调度，系统任务回到正确私有服务 | `c0ee504`、`73dc38d`、`82cef39`、`4c94fed` |
| [页面和回调](guest-callbacks.md) | 清单匹配、别名、页面栈、结果、重建、广播与服务回调。创建进程退出后再发送三类令牌 | `918e182`、`cef9014`、`362f199`、`be0e3c2` |
| [应用与存储](guest-apps.md) | 减少重复解析 APK，分离数据库、偏好、语言和网页数据，测试多进程合并偏好与 WebView 重启 | `22fb6b3`、`f5e9e78`、`b3cec60`、`0d4bb27`、`780b163` |
| [通知与应用适配](app-compatibility.md) | 聊天回复、清除回调、群聊摘要、进度、渠道与标签。商店只预热必要依赖，按清单区分后台接收器 | `568e31f`、`bfc8fbb`、`c7d42d8` |

## 后续变更

- `0e81ca2` 和 `5e74321` 补充了按进程、UID 和 Intent 查询 Provider，以及不指定包名时的四类组件查询。容器和设备中有同名包时采用当前容器分包。保留系统已有默认项，仅当系统无处理者且发起应用是唯一匹配方时自动打开本应用页面。
- `c45b533`、`3ca58ad` 和 `f78c3fd` 引入跨覆盖更新保持稳定的安装标识。卸载重装后旧回调不能投给新分身，旧任务会被撤销，过期的调度器不能改变新安装的任务。详见安装、回调和实例路由三份分项记录。
- `d31d817`、`cdb624c` 和 `6c4ad51` 补充了分享选择页、三款实包的 19 项检查和分身范围内的通知批量撤销。实包清单查询结果见[应用适配](app-compatibility.md)。
- `6bb33ea` 验证单图和多图分享、内容读取以及授权撤销。仅转交当前可读的临时授权。`330239a` 和 `d1fb1cd` 将 Android 14 起的批量取消闹钟限定到发起方的安装实例。
- `d656176`、`81f9af6` 和 `af73766` 收紧宿主中继和跨包调用的可用范围，增加独立签名临时应用。`13c7697` 解决缓存进程冻结时卸载超时。`aa72508` 让声明了独立进程的 Provider 在自身进程处理调用和查询，见[跨应用组件](peer-components.md)。

- `2e16ea0` 新增跨进程内容通知和分身间的私有监听隔离。`ce42ca1` 统一服务启动、绑定、停止、解绑和 JobScheduler 对清单进程的选择。
- `1504901` 恢复应用和页面图标、标签及 XML 资源。按登记的 APK、语言和显示配置缓存，切换语言时不改动宿主配置。
- `260b34d` 将 ADB 测试入口限制在 Debug 变体。`f09873f` 将应用版本改为 `0.1.3`，内部版本号为 4。用户可见的改动见[更新日志](../../CHANGELOG.md)。

## 设备回归记录

北京时间 2026-12-19，在 Android 15 x86_64 模拟器上复测 `0.1.3` 调试构建。145 项主回归、9 项跨应用、3 项分包安装和 19 项实际应用只读检查全部通过，共 176 项。设备回归包含四项 WebView 测试，详细条件见[网页渲染与多进程](guest-apps.md)。

同次验证通过了 383 项 JVM 单元测试和 5 项本地静态检查。设备端宿主、仪器测试包和探针与本机构建的 SHA-256 一致。没有新增临时分身或测试包残留。

本机调试环境保留了已导入的测试应用。GitHub Actions 从仓库中的源码构建，不包含本机预置的 APK。正式包在 CI 构建后由维护者在本机签名。

## 复测方法

可以使用 [verify_guest_workflows.ps1](../../tools/verify_guest_workflows.ps1) 一次运行全部步骤。未准备本机对照 APK 和反编译目录时去掉 `-IncludeLocalAudit`，未导入三款应用时去掉 `-IncludeInstalledApps`。运行成功后可查看 `.verify/verified-build.json` 中的调试包哈希、设备信息及各组测试计数。

```powershell
.\tools\verify_guest_workflows.ps1 -Serial 127.0.0.1:5555 -IncludeInstalledApps -IncludeLocalAudit
```

也可以在仓库根目录用 PowerShell 逐项执行。设备脚本会更新调试宿主、测试 APK 和自有容器探针。分包脚本使用本次创建的随机包名，最后移除自己的测试包。避免和手工使用同一宿主的操作并行。

```powershell
adb connect 127.0.0.1:5555
adb -s 127.0.0.1:5555 get-state
.\tools\verify_guest_callbacks.ps1 -Serial 127.0.0.1:5555
.\tools\verify_guest_peers.ps1 -Serial 127.0.0.1:5555
.\tools\verify_split_installs.ps1 -Serial 127.0.0.1:5555
.\tools\verify_guest_apps.ps1 -Serial 127.0.0.1:5555
py tools/audit/index_apks.py --check
node tools/audit/index_binder_contracts.cjs --check
node tools/audit/index_app_sources.cjs --check
node tools/audit/index_jadx_gaps.cjs --check --recovered
node tools/audit/index_jadx_gaps.cjs --app --check --recovered
```

构建产物位于 `OpenGBox-app/app/build/outputs/apk/debug/app-debug.apk`。使用 `git -c core.commitGraph=false log --oneline 44df111..v0.1.3` 查看全部接续提交。构建输出与原始审查材料保存在本机，源码仓库中保留复测脚本、索引和结论。

## 仍需验证

优先核对整机重启后的任务、后台长时调度、跨包受限组件在动态授权变化后的行为。应用侧还需真实 ARM64 设备、其他系统版本、不同 WebView 版本，以及获得相应授权后的账户和下载流程。对未测试的 Chrome、YouTube、WhatsApp、地图和厂商系统，静态引用只用于确定测试方向。
