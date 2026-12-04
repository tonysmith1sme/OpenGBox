# GBox 逆向分析与 OpenGBox 开源仿制计划（全本）

> 样本：`GBox_1.8.4.02.apk`（`com.gbox.android`，versionCode 1080402）
> SHA-256：`E19F71B249AE190067C52DE84C586696315B8E305192C56710961FA72334F5AD`
> 本文由 `docs/` 下各分册合并而成；分册可单独阅读，全本适合整体评审。

## 目录

- 导读
- 第一部分 逆向方法与原始数据
- 第二部分 运行架构总览
- 第三部分 容器内核 vlite
- 第四部分 GMS · 账号 · 认证链路
- 第五部分 商店与下载管线
- 第六部分 宿主业务与运营模块
- 第七部分 microG 改造分析
- 第八部分 开源仿制总体设计
- 第九部分 实施路线图与里程碑
- 第十部分 风险、许可证与合规
- 第十一部分 测试与验证方案
- 第十二部分 完整性与环境校验兼容方案
- 第十三部分 M3 native IO 重定向设计
- 第十四部分 反检测与 Integrity 照搬实现
- 第十五部分 M4/M5 实现说明
- 第十六部分 真机协议抓取结果
- 第十七部分 离线可完成部分的实现（身份改写 / 回调注入 / 多 Activity）
- 第十八部分 内置 microG 与离线部署
- 第十九部分 Service、通知与推送的容器化
- 第二十部分 多进程与容器内并发
- 第二十一部分 跨进程 Service
- 第二十二部分 商店管线
- 第二十三部分 多开与更新检查
- 第二十四部分 native 规则分组、角标与快捷方式
- 第二十五部分 进程独占、悬浮窗与无障碍代理
- 第二十六部分 让 guest 自己的无障碍服务跑起来
- 第二十七部分 容器引擎结构对齐 GBox（R1）
- 第二十八部分 容器引擎结构对齐 GBox（R2）
- 第二十九部分 容器引擎结构对齐 GBox（R3）
- 第三十部分 容器引擎结构对齐 GBox（R4）
- 第三十一部分 容器引擎结构对齐 GBox（R5）
- 第三十二部分 容器引擎结构对齐 GBox（R6）
- 第三十三部分 容器引擎结构对齐 GBox（R7）
- 第三十四部分 容器引擎结构对齐 GBox（R8）
- 第三十五部分 容器引擎结构对齐 GBox（R9）
- 第三十六部分 容器引擎结构对齐 GBox（R10）
- 第三十七部分 容器引擎结构对齐 GBox（R11）
- 第三十八部分 容器引擎结构对齐 GBox（R12）
- 第三十九部分 结构对齐状态盘点（R13）
- 附录 A 组件与关键类清单
- 附录 B 配置与数据格式

---


# 导读

本仓库是两件事的合集：

1. **逆向分析**：对 `GBox_1.8.4.02.apk`（包名 `com.gbox.android`）做静态分析，还原它“在容器里跑 GMS”的完整工作原理；
2. **仿制计划**：给出一个**开源、可复现、合规**的等价实现方案（代号 **OpenGBox**）的总体设计、路线图、风险与验收方案。

> 分析样本 SHA-256：`E19F71B249AE190067C52DE84C586696315B8E305192C56710961FA72334F5AD`
> 分析产物目录：`.analysis/`（反编译代码、提取的内置 APK、脚本、中间数据）

---

### 一分钟结论

| 问题 | 结论 |
|---|---|
| GBox 是什么？ | 一个“容器 + 假 GMS”的产品：自研容器内核 `com.vlite.sdk` + 内置 microG 改造版冒充 `com.google.android.gms` + 真 Play 商店 + 伴生 helper |
| 它怎么骗过系统？ | 组件代理（100 槽位 Stub）、7 组系统服务 Hook、native IO 重定向（ByteHook）、包/签名/版本伪造、Binder 调用身份改写、自建 AccountManager 服务 |
| 难在哪？ | 不在容器，在**让 Play 商店与第三方 SDK 相信 microG 就是官方 GMS**（版本号/签名/服务应答/账号链路） |
| 能复刻吗？ | 能。自研容器（Apache-2.0）+ 官方 microG（Apache-2.0）+ 开源商店客户端（GPL 隔离）即可覆盖 90% 场景 |
| 最大的坑？ | 借用 VirtualApp 系代码的许可问题、分发 Play 商店 APK、以及"服务端验签的完整性校验无法在客户端伪造"这一物理边界 |

---

### 文档导航

**想一次读完**：看 [`GBox-逆向分析与OpenGBox仿制计划-全本.md`](GBox-逆向分析与OpenGBox仿制计划-全本.md)（各分册合并版），或直接打开 [`GBox-逆向分析与OpenGBox仿制计划.docx`](GBox-逆向分析与OpenGBox仿制计划.docx)（含 216 个标题 / 87 张表，适合评审与批注）。

**想按主题查阅**：见下表。

| 文档 | 内容 | 读者 |
|---|---|---|
| [01 逆向方法与原始数据](01-逆向方法与原始数据.md) | 工具链、APK 结构、dex/native/组件统计、内置三件套、后端域名、包结构地图 | 想复现分析的人 |
| [02 运行架构总览](02-运行架构总览.md) | 三层架构图、进程模型、启动时序、GMS 拼装方式、与 VirtualApp 的异同 | 所有人（先读这篇） |
| [03 容器内核 vlite](03-容器内核-vlite.md) | 生命周期代理、组件代理、系统服务 Hook 清单、IO/属性重定向、隔离模型 | 系统工程师 |
| [04 GMS·账号·认证链路](04-GMS与账号链路.md) | GMS 桥、Binder 身份代理、账号服务、签名与版本伪装 | 系统/逆向 |
| [05 商店与下载管线](05-商店与下载管线.md) | Play 协议客户端、token 来源、OBB/splits、安装与状态同步 | 应用/后端 |
| [06 宿主业务与运营模块](06-宿主业务与运营模块.md) | 首启流程、预置包、应用管理、后端接口、商业化、帮助中心 | 产品/应用 |
| [07 microG 改造分析](07-microG改造分析.md) | 改造点清单、与上游差异、复刻时的取舍 | 逆向/系统 |
| [08 开源仿制总体设计](08-开源仿制总体设计.md) | 技术选型（含被否方案）、模块划分、接口契约、数据布局、伪造策略 | 架构师 |
| [09 实施路线图与里程碑](09-实施路线图与里程碑.md) | P0–P4 阶段、任务拆解、估时、人力、门禁 | 项目负责人 |
| [10 风险、许可证与合规](10-风险许可证与合规.md) | 许可证矩阵、法律风险登记、合规红线、隐私设计、发布渠道 | 负责人/法务 |
| [11 测试与验证方案](11-测试与验证方案.md) | 基准应用集、GMS 自检用例、设备矩阵、指标与门禁 | 测试/QA |
| [12 完整性与环境校验兼容方案](12-完整性与环境校验兼容方案.md) | Play Integrity / SafetyNet / DroidGuard 的链路、三种策略、远程代签协议、风险边界 | 系统/后端 |
| [13 M3 native IO 重定向设计](13-M3-native-IO重定向设计.md) | ByteHook 方案、需 Hook 的函数清单、JNI 契约、施工步骤与降级策略 | native/系统 |
| [14 反检测与 Integrity 照搬实现](14-反检测与Integrity照搬实现.md) | GBox 原始做法 → 本项目实现对照、空快照/云机等价物、阻塞点 | 系统/逆向 |
| [15 M4/M5 实现说明](15-M4M5实现说明.md) | microG 下载安装、账号数据面、PackageManager 应答层与已知限制 | 系统/应用 |
| [16 真机协议抓取结果](16-真机协议抓取结果.md) | 真机上抓到的 Integrity 链路、Play 商店提供方、`-7 APP_UID_MISMATCH` 的来由 | 系统/逆向 |
| [17 离线实现补充](17-离线实现补充（身份改写与多Activity）.md) | 身份自洽化、回调注入、GMS broker 网关、AM 代理与多 Activity、双 ABI 与瘦身、真机验收清单 | 系统/应用 |
| [18 内置 microG 与离线部署](18-内置microG与离线部署.md) | 把 microG 打进 APK、`-hw` 变体选择、sha256 锁定、运行期解包装容器、guest native 库、体积与磁盘占用 | 应用/发布 |
| [19 Service、通知与推送容器化](19-Service通知与推送容器化.md) | Service 生命周期宿主、通知接管与重发、推送网关与华为通道判定、与 GBox 功能差距 | 系统/应用 |
| [20 多进程与容器内并发](20-多进程与容器内并发.md) | 槽位→独立进程（`:g1..:g8`）、与 `:vlapp01..64` 的对照、线程模型与加锁点、真机验收 | 系统/架构 |
| [21 跨进程 Service](21-跨进程Service.md) | 主进程中转 + 进程代理、线协议、路由决策、与 GBox `servicehook` 的对照 | 系统 |
| [22 商店管线](22-商店管线.md) | 目录 JSON → 下载（校验）→ split/OBB 安装 → 运行期合并、与 GBox 商店的差距 | 应用/系统 |
| [23 多开与更新检查](23-多开与更新检查.md) | 同应用多实例（实例号/槽位/uid/数据目录隔离）、目录版本比对与"可更新" | 应用/系统 |
| [24 native 规则分组与角标快捷方式](24-native规则分组与角标快捷方式.md) | IO 规则按包名分组、实例号分进程、通知角标与厂商广播、桌面快捷方式 | 系统/应用 |
| [25 进程独占、悬浮窗与无障碍](25-进程独占与悬浮窗无障碍.md) | 16 进程 + 独占分配表、native 进程归属、悬浮球与 SYSTEM_ALERT_WINDOW、无障碍代理 | 系统 |
| [26 guest 无障碍服务代跑](26-guest无障碍服务代跑.md) | 宿主代跑 guest 的 AccessibilityService、事件过滤、能力边界 | 系统/应用 |
| [27 容器引擎结构对齐 R1](27-容器引擎结构对齐GBox-R1.md) | GBox SDK 结构取证、1200 组件桩与 64 槽位进程落地、stubId 编码、后续路线 | 系统/架构 |
| [28 容器引擎结构对齐 R2](28-容器引擎结构对齐GBox-R2.md) | 包分层归位（`engine/reflect`、`engine/systemservice`、`engine/servicehook`）与可重跑搬迁脚本 | 系统/架构 |
| [29 容器引擎结构对齐 R3](29-容器引擎结构对齐GBox-R3.md) | `engine/client` 分层、`hook/` 清空、ActivityThread 托管入口（`InstrumentationProxy`） | 系统/架构 |
| [30 容器引擎结构对齐 R4](30-容器引擎结构对齐GBox-R4.md) | `server/virtualservice`、`context`、`servicehook` 归位 | 系统/架构 |
| [31 容器引擎结构对齐 R5](31-容器引擎结构对齐GBox-R5.md) | `runtime/` 清零、`engine` 九层成型、manifest 类名同步 | 系统/架构 |
| [32 容器引擎结构对齐 R6](32-容器引擎结构对齐GBox-R6.md) | 顶层 9 包并入 `engine`、GBox↔我们的**最终包对照表**、六轮汇总 | 系统/架构 |
| [33 容器引擎结构对齐 R7](33-容器引擎结构对齐GBox-R7.md) | logger/event/trace/annotation 辅助包；GBox 20 个包全部有对应 | 系统/架构 |
| [34 容器引擎结构对齐 R8](34-容器引擎结构对齐GBox-R8.md) | 日志收敛到 Logger、SystemServiceHooks 登记表（GBox p000 服务名清单） | 系统/架构 |
| [35 容器引擎结构对齐 R9](35-容器引擎结构对齐GBox-R9.md) | 系统服务观察层（package/user/location/telephony），Hook 覆盖 6/6 | 系统/架构 |
| [36 容器引擎结构对齐 R10](36-容器引擎结构对齐GBox-R10.md) | Hook 覆盖率与观察层状态可视化（设置页） | 系统/应用 |
| [37 容器引擎结构对齐 R11](37-容器引擎结构对齐GBox-R11.md) | 语义化优先级：观察计数 + 改写风险的排序规则 | 系统/架构 |
| [38 容器引擎结构对齐 R12](38-容器引擎结构对齐GBox-R12.md) | transaction code 直方图（语义化落点数据） | 系统/架构 |
| [39 结构对齐状态盘点 R13](39-结构对齐状态盘点-R13.md) | 已对齐/部分对齐/未对齐的可核对清单与后续优先级 | 系统/架构 |
| [附录 A 组件与关键类清单](appendix/A-组件与关键类清单.md) | 1378 个组件归类、导出组件攻击面、关键类角色 | 系统工程师 |
| [附录 B 配置与数据格式](appendix/B-配置与数据格式.md) | 预置清单、安装登记、设备模板、GMS 策略、权限策略、日志 | 应用工程师 |
| [附录 C 组件清单 CSV](appendix/A-组件清单.csv) | 1378 条组件（type/name/process/exported/authorities/permission） | 检索用 |
| `.analysis/reports/01..05-*.md` | 五份专题长篇报告（82KB/53KB/169KB/39KB/…），逐行证据与未解之谜 | 深挖用 |

---

### 目录结构

```
OpenGBox/
├── GBox_1.8.4.02.apk        # 分析样本（不随发布分发）
├── docs/                    # 本套文档（交付物主体）
│   └── appendix/
├── OpenGBox-app/            # 仿制工程的 Android 脚手架（待按 08 的模块划分改造）
└── .analysis/               # 逆向产物（体积大，不入库）
    ├── apktool/             # apktool 解包：Manifest、res、smali
    ├── jadx/                # jadx 反编译 Java 源码
    ├── samples/             # 提取的内置 APK 与原生库
    ├── raw/                 # 清单树、badging、字符串表、URL 表
    ├── scripts/             # 分析脚本（可复跑）
    └── reports/             # 各专题分析中间报告
```

---

### 复现分析

```powershell
## 1) 工具链（首次）
##    下载 Temurin JDK17 / apktool 3.0.3 / jadx 1.5.7 到 .tools/（步骤见 01）

## 2) 反编译
$env:JAVA_HOME='E:\OpenGBox\.tools\jdk-17.0.21.1+2'
java -Xmx4g -jar .tools\apktool.jar d -f -o .analysis\apktool GBox_1.8.4.02.apk
.tools\jadx\bin\jadx.bat -d .analysis\jadx --no-res --no-imports -j 8 GBox_1.8.4.02.apk

## 3) 统计数据
python .analysis\scripts\dex_stats.py GBox_1.8.4.02.apk
python .analysis\scripts\manifest_procs.py .analysis\raw\manifest_tree.txt
python .analysis\scripts\manifest_to_csv.py .analysis\raw\manifest_tree.txt docs\appendix\A-组件清单.csv
```

---

### 仿制工程的下一步

1. 读 [02](02-运行架构总览.md) → [08](08-开源仿制总体设计.md) → [09](09-实施路线图与里程碑.md)；
2. 按 08 §3 把 `OpenGBox-app/` 从“单模块脚手架”改成 `app / core-api / core-container / core-native / core-gmscompat / preset / helper` 多模块；
3. 从 09 的 **T0.2 Stub 生成器** 开始动手（这是所有后续工作的前置）；
4. 每完成一个里程碑，按 [11](11-测试与验证方案.md) 跑门禁。

---

### 使用边界（简述）

本项目面向“在缺少 Google 服务的设备上运行依赖 GMS 的普通应用”，在实现上**照搬 GBox 的容器与反检测手法**
（组件代理、系统服务 Hook、native IO/属性重定向、Binder 身份自洽、完整性请求接管，见 [14](14-反检测与Integrity照搬实现.md) 与 [17](17-离线实现补充（身份改写与多Activity）.md)）；
仍然**不提供**：静默安装分发、账号池/代登录、破解与去 DRM、分发 Google 专有二进制。
Play Integrity 这类由 Google 服务器签发 verdict 的校验，客户端只能"直通/远程代签/空快照"，无法凭空生成可通过验签的 token —— 这是协议边界，不是实现取舍。

---


# 第一部分 逆向方法与原始数据

> 目标样本：`GBox_1.8.4.02.apk`
> SHA-256：`E19F71B249AE190067C52DE84C586696315B8E305192C56710961FA72334F5AD`
> 大小：124,361,684 字节（118.6 MB）
> 包名：`com.gbox.android`｜versionCode `1080402`｜versionName `1.8.4.02`
> minSdk 21｜targetSdk 28｜compileSdk 34｜原生 ABI：`arm64-v8a`、`armeabi-v7a`

本文件只记录“怎么拆”和“拆出来是什么”，结论性分析放在 02–07。

---

### 1. 工具链（可在 Windows 上一键复现）

样本目录中不含任何商用逆向工具，全部为开源工具，已放在 `E:\OpenGBox\.tools`：

| 工具 | 版本 | 用途 |
|---|---|---|
| Temurin JDK | 17.0.21.1+2 | 运行 apktool / jadx |
| Apktool | 3.0.3 | 解资源、AndroidManifest、smali |
| jadx | 1.5.7 | 反编译 Java 伪代码 |
| aapt2 / aapt | build-tools 36.0.0 | 快速读 AndroidManifest、badging |
| Python | 3.15 | 自写脚本：dex 字符串表、ELF 符号、清单统计 |
| adb / Android SDK | platform-tools | 动态验证（可选） |

复现命令：

```powershell
$env:JAVA_HOME='E:\OpenGBox\.tools\jdk-17.0.21.1+2'
java -Xmx4g -jar .tools\apktool.jar d -f -o .analysis\apktool GBox_1.8.4.02.apk
.tools\jadx\bin\jadx.bat -d .analysis\jadx --no-res --no-imports -j 8 GBox_1.8.4.02.apk
```

产物：

- `.analysis/apktool/`：AndroidManifest.xml（明文）、res/、smali/（6 个 dex 的 smali，约 110 MB）
- `.analysis/jadx/sources/`：Java 伪代码（约 1.8 万个文件，245 处反编译报错，集中在混淆类，不影响主干分析）
- `.analysis/samples/`：从 assets 中提取的四个内置 APK 与原生库
- `.analysis/raw/`：清单树、badging、字符串表等中间产物
- `.analysis/scripts/`：自写分析脚本（见附录）

> jadx 反编译存在 245 处失败，属于正常现象：`com.vlite.sdk.p000.*` 是控制流平坦化 + 字符串加密的混淆包，jadx 只能给出近似伪代码。分析策略是“看类名/调用关系/常量”而不是逐行还原。

---

### 2. APK 顶层结构

| 区域 | 条目数 | 解压后大小 | 说明 |
|---|---|---|---|
| `res/` | 2067 | 16.5 MB | 资源；`res/color*` 是渐变主题色（197 个） |
| `classes*.dex` | 6 | 45.1 MB | 代码主体 |
| `lib/arm64-v8a` | 12 | 3.77 MB | 原生库 |
| `lib/armeabi-v7a` | 12 | 3.10 MB | 原生库（32 位） |
| `assets/` | 30 | 0.51 MB | 配置、证书、动画、预置应用 |
| `assets/preset_apps/` | 4 | 106.75 MB | **内置 GMS 生态包（重点）** |
| `org/bouncycastle`、`google/protobuf` 等 | — | — | 打包进 dex 的第三方类 |
| 根目录 `*.proto` | 3 | — | Play 协议定义（见 05） |

#### 2.1 dex 统计

| dex | 类数 | 方法引用 | 字段引用 | 字符串 | 大小 |
|---|---|---|---|---|---|
| classes.dex | 8,837 | 65,444 | 40,570 | 65,510 | 9.60 MB |
| classes2.dex | 2,578 | 65,331 | 17,474 | 24,680 | 5.39 MB |
| classes3.dex | 6,332 | 65,467 | 49,818 | 51,431 | 7.51 MB |
| classes4.dex | 9,735 | 65,414 | 39,430 | 54,776 | 8.83 MB |
| classes5.dex | 9,496 | 65,377 | 27,549 | 41,804 | 9.27 MB |
| classes6.dex | 519 | 3,562 | 1,625 | 3,346 | 0.39 MB |
| **合计** | **37,497** | **330,595** | **200,466** | **241,547** | 40.99 MB |

#### 2.2 原生库

| 库 | arm64 大小 | 判定 |
|---|---|---|
| `libvlitecore64.so` | 873 KB | **容器内核原生层**：ByteHook 内联 Hook + IO 重定向（导出 `JNI_OnLoad`、`bytehook_*`、`startIOHook`） |
| `libvlitecore32.so` | 709 KB | 同上（32 位） |
| `libloader32/64.so` | 64/73 KB | 极小的 ELF 装载器（`__libc_init` + `dlopen`/`dlsym`），用于在目标进程内加载 preload |
| `assets/libpreload32/64.so` | 120/176 KB | 预加载载荷（`_start_thread`、`_syscall`），配合 loader 注入 |
| `libTransform.so` | 9/17 KB | 资源/字节变换小工具 |
| `libucs-credential.so` | 296/232 KB | 凭据（Credential Manager / 账号选择器）相关 |
| `libmmkv.so` | 461/268 KB | 腾讯 MMKV KV 存储 |
| `libxcrash.so` + `libxcrash_dumper.so` | 73+108 KB | 爱奇艺 xCrash 崩溃捕获 |
| `libBugly_Native.so` | 190 KB | 腾讯 Bugly Native 崩溃上报 |
| `libscannative.so` | 483 KB | 扫码（zxing 系） |
| `libglide-webp.so` | 428 KB | Glide WebP 解码 |

`libvlitecore64.so` 的动态导入里有 `open/__open_2/openat/fopen/fstat/stat/lseek/pread64/read/write/close/mmap`、`__system_property_get`、`android_dlopen_ext`、`dl_iterate_phdr`、`prctl`、`mprotect` 等；导出符号里同时存在 `bh_*`（ByteHook 全套）与 `bytesig_*`（信号式 Hook）。这与“容器在做文件系统重定向 + 属性伪装”的判断一致（详见 03）。

#### 2.3 内置预置应用（`assets/preset_apps/`）

`assets/preset_app_versions.json` 是权威清单（含 sha256）：

| 文件 | 安装后的包名 | 版本 | versionCode | 大小 | 实质 |
|---|---|---|---|---|---|
| `MG-250952077.apk` | `com.google.android.gms` | `25.09.52 (092007-789889203)-gbox-0920` | 250952077 | 37.9 MB | **microG 改造版**（应用名 "microG Services"） |
| `MGC.apk` | `com.android.vending.mgc` | `40.2.48-gbox-0708` | 84024869 | 3.3 MB | **microG Companion 改造版**（应用名 "microG Companion"），入口 `org.microg.vending.ui.MainActivity` |
| `gpstore400013.apk` | `com.android.vending` | `40.0.13-23 [0] [PR] 612537281` | 84001300 | 58.9 MB | **真正的 Google Play 商店** |
| `gbox-helper.apk` | `com.gbox.android.helper` | `1.0.23` | 123 | 6.7 MB | GBox 伴生进程：`CredentialSelectorActivity`、`BrowserActivity`、`IntentActivity`（GET_CONTENT） |

这是整套产品的“心脏”：**用 microG 冒充 GMS + 真 Play 商店 + 自研伴生壳**。三个包的 versionCode 体系（250952077 / 84024869 / 84001300）是刻意对齐 Google 真实版本的假版本号，用于通过 Play 商店对 GMS 的最低版本与 API 检查（详见 07）。

#### 2.4 其它关键资产

| 文件 | 内容 |
|---|---|
| `assets/pubkey` | 64 字节 hex（`47ad2a26…9795db`），API 响应签名/校验公钥 |
| `assets/clean_process.json` | 名为“清理进程”，实际是 Lottie 动画（76 KB，`"v":"5.8.1"`），属干扰命名 |
| `assets/hmsrootcas.bks`、`grs_*.json`、`hmsincas.bks` | 华为 HMS/AGC SDK 全套资源 |
| `assets/openmeasure/omsdk-v1.js`、`mediaView/*` | 广告测量（OM SDK）与广告落地页 |
| `GooglePlay.proto` / `AcquireApp.proto` / `CrashReportApi.proto` | Play Store 协议缓冲定义，直接拷进 APK 根目录（详见 05） |

---

### 3. AndroidManifest 规模

| 项 | 数量 | 说明 |
|---|---|---|
| `<activity>` | 909 | 其中 **800** 个是容器 Stub（100 槽位 × 8 种形态），业务 Activity 约 100 个 |
| `<service>` | 325 | 其中 **500** 个是容器 Stub（100 槽位 × 5 种：Service/ForegroundService/TelecomService/…） |
| `<provider>` | 125 | 其中 100 个 `ContentProvider01..64` |
| `<receiver>` | 19 | 业务广播 |
| `uses-permission` | 180 | 见 06 的权限归类 |
| `:vlapp01 … :vlapp64`（十六进制，共 100 个） | 每进程 12 个组件 | 容器 app 槽位 |

Stub 家族（`com.vlite.sdk.proxy.ComponentProxyStubs$*`）：

```
Activity01..64                (100)   普通 Activity
ActivityPortrait01..64        (100)   强制竖屏
ActivityLandscape01..64       (100)   强制横屏
ActivityPIP01..64             (100)   画中画
ActivityPIPPortrait/Landscape (200)   PIP + 方向
ActivityDialog01..64          (100)   对话框主题
ActivityDialogLandscape01..64 (100)   对话框 + 横屏
Service01..64                 (100)
ForegroundService01..64       (100)
TelecomService01..64          (100)
ContentProvider01..64         (100)
```

结论：**同一时刻最多 100 个“虚拟 App 槽位”**，每个槽位绑定一个 `:vlappXX` 进程；Activity 按“形态 × 槽位”预留桩，Stub 数量是容量设计而不是功能设计。

#### 3.1 入口

```
launchable-activity = com.gbox.android.SplashActivity
application label   = GBox
```

#### 3.2 自定义权限

| 权限 | 用途 |
|---|---|
| `com.gbox.android.permission.access` | 宿主内部跨进程访问 |
| `com.gbox.android.mg.checkenv` | 保护 `CheckEnvProvider`（`com.gbox.android.check_env`），供内置 microG 反查“我是否运行在 GBox 容器里” |
| `com.gbox.android.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | AndroidX 动态广播保护 |

`CheckEnvProvider` 与 `HostApiServiceProvider`（`com.gbox.android.host_api`）是**宿主与容器内 microG/Play 的私有握手通道**，详见 04。

---

### 4. 后端与外部端点（dex 字符串表提取）

| 域名 | 用途（初判） |
|---|---|
| `api.gboxlab.com` / `api-bk.gboxlab.com` | 主 API / 备用线路（配置、版本、账号、VIP） |
| `analysis.gboxlab.com` / `crash.gboxlab.com` | 埋点 / 崩溃上报（另有 Bugly、华为分析） |
| `faq.gboxlab.com` | 帮助中心 / FAQ Web |
| `gbox-plugin2.oss-accelerate.aliyuncs.com`、`oss-cn-hangzhou`、`oss-ap-southeast-1` | 阿里云 OSS：插件/资源下载（`com/gbox/aliyun/oss/**`） |
| `android.clients.google.com` | Play 协议（checkin/auth/download） |
| `play-fe.googleapis.com`、`play.google.com` | Play 前端/详情页 |
| `accounts.google.com` | 网页登录桥（`EnterpriseWebActivity`、`XWebActivity` 里对 `auth_token=`、`/o/oauth2/`、`accountchooser` 做拦截判定） |
| `android.bugly.qq.com`、`h.trace.qq.com` | Bugly 崩溃/性能 |
| `cs-wspace01.vmos.cn:28080`、`192.168.22.220:8087` | 开发/内测残留地址（可忽略） |

---

### 5. 包结构地图（代码层）

`com.vlite.sdk`（容器内核，7,913 个类中约 3,000 个）：

```
com.vlite.sdk
├── a..i.java                 对外门面（LiteSDK 接口实现，532 行的 a.java 是总入口）
├── application/              InstrumentationProxy 及生命周期代理（a..u）
├── client/
│   ├── hook/service/         am(ActivityManager) pm(PackageManager) app system
│   │                        wifi network_score recovery credential 共 7 组 Hook
│   ├── virtualservice/       accounts、location 等“虚拟系统服务”
│   ├── customservice/device/ 设备信息
│   └── receiver/             Application、DownloadReceiverCompat
├── server/                   Binder 服务端实现（504 类）+ virtualservice/customservice
├── proxy/                    宿主进程里的 Stub 组件（ComponentProxyStubs、StubService、
│                             GPAddAccountActivity、ChooseTypeAndAccountActivity、
│                             ChooseAccountTypeActivity、ResolverActivity、NotificationServiceStub…）
├── servicehook/              动态代理 Hook 框架（a.java 基类 + h.java 结果容器 + media/*）
├── systemservice/            系统服务获取/包装
├── gms/                      GMS 专用桥（a.java + proxy/a..k.java，见 04）
├── context/                  Context/Resources/PackageInfo 伪造（含 systemservice/ 子包）
├── reflect/                  按 Android 版本分档的反射封装（519 类，android/*、com.android.internal/*）
├── compat/                   LiteCompatibility 行为开关（按 ROM/版本降级）
├── jni/Native                native 方法声明
├── model/ event/ logger/ trace/ utils/ annotation/
└── p000/                     混淆内核（控制流平坦化 + 字符串加密，真正的调度逻辑）
```

`com.gbox.android`（业务层，约 4,900 个类）：

```
com.gbox.android
├── SplashActivity / activities/ (494)     业务 Activity
├── helpcenter/ (865)                      服务台、FAQ、自检、诊断
├── download/ (475)                        Play 协议下载管线（见 05）
├── manager/ (234)                         应用/容器/配置管理
├── utils/ (452)                           GBoxMarketEnvChecker(44KB) 等
├── appsupdate/ (241)                      应用更新中心
├── databinding/ (214) / fragments/ (175) / view/ (101) / dialog/ (129)
├── response/ (209) / http/ (57) / request/ (8)   Retrofit 接口层
├── components/ (155)                      AccountManager 服务、广播、Provider
├── provider/ (27)                         CheckEnvProvider、HostApiServiceProvider、GPContentProvider…
├── cache/ database/ (13) listeners/ (34) badge/ (34)
├── plugin/ (33)                           动态插件
├── vip/ (29) pay/ (29) ad/ (67) popup/ (21) guide/ (15)  商业化
├── account(s)/ (accounts/)                账号桥
├── xapp/ (56)                             网页应用容器（XWebActivity）
├── scan/ (8) huawei/ (16) push/ (7) feedback/ (79)
└── aliyun/oss/ (18) 版本/上报/工具
```

---

### 6. 字符串混淆的两套方案（分析时必读）

样本对关键常量（包名白名单、Binder 接口描述符、字段名）做了加密，出现两套解码器，都放在被混淆的类里：

1. **位运算表法**（`com.vlite.sdk.gms.a`）：静态块里有一张 1078 字符的密文表 `m`，密钥 `n = 859565151797114390`，
   `plain[i] = (m[off+i] ^ (i*n)) ^ keyChar`，`keyChar/len/off` 由 `TextUtils`、`ViewConfiguration`、
   `Color` 等 **Android API 的返回值**参与运算，静态分析时必须先确定这些 API 在目标版本上的返回值，或改用“结果必须是可打印 ASCII”的约束求解。
2. **四元密钥法**（`com.vlite.sdk.gms.proxy.g.a(String,int,char,String,String,Object[])`）：
   两段 4 字符密钥（其中一段全 `\0`）+ 轮转状态机（`*32718 % 65535`）+ `ActionBar/Fragment/LoaderManager` 三个静态盐，
   最终 `out[i] = ((cipher[i] ^ state) ^ ActionBar) ^ LoaderManager ^ Fragment`；这里的常量可静态求值（`MeasureSpec.makeMeasureSpec(0,0)=0`、`Process.myPid()>>22=0`），因此 **这套密文可以离线完整还原**。

复刻时的启示：我们自己不需要混淆，但必须知道“被加密的字符串往往是包名/接口名”，这是判断 GMS 兼容面白名单的最快入口。

---


# 第二部分 运行架构总览

> 本文给出“GBox 到底是怎么跑起来的”的全局图。逐层细节见 03–07，复刻方案见 08–11。
> 标注 **【已证实】** 的结论都能在 `01` 的原始数据或反编译产物里找到直接证据；标注 **【推断】** 的是基于调用关系的合理推论，复刻时需实测确认。

---

### 1. 三层架构

```
┌──────────────────────────────────────────────────────────────────────────────┐
│ ① 宿主层  com.gbox.android（GBox 本体，用户安装的那一个 APK）                  │
│                                                                              │
│   UI：SplashActivity / MainActivity / 应用列表 / 设置 / 帮助中心(865类)        │
│   业务：应用管理(manager) · 预置包安装 · 更新(appsupdate) · 下载(download)      │
│      · 账号桥(components) · VIP/支付/广告 · 插件(plugin) · 网页壳(xapp)        │
│   系统集成：AccountManager 服务实现、CheckEnvProvider、HostApiServiceProvider   │
│             、通知/角标/快捷方式/悬浮窗、180 条权限                            │
└───────────────▲──────────────────────────────────────────┬───────────────────┘
                │ 同进程 API（com.vlite.sdk.a 门面）        │ Binder / Provider / 广播
┌───────────────┴──────────────────────────────────────────▼───────────────────┐
│ ② 容器内核层  com.vlite.sdk（"vlite"，约 3,000 类 + 2 个 .so）                 │
│                                                                              │
│  Server 侧（宿主主进程 & :vlappXX 的管家）                                     │
│    · server/ 504 类：VAMS(Activity) / VPMS(Package) / VUser / VAccount …      │
│    · package.ini 式安装登记、虚拟 uid、虚拟数据目录                            │
│  Client 侧（注入到每个 :vlappXX 进程）                                         │
│    · application/InstrumentationProxy 生命周期代理                            │
│    · client/hook/service/{am,pm,app,system,wifi,network_score,credential,     │
│      recovery} 7 组 Hook（servicehook/ 是通用动态代理框架）                    │
│    · context/ Context/Resources/PackageInfo/ApplicationInfo 伪造               │
│    · proxy/ 宿主里的 Stub 组件（100 槽位 × 8 种 Activity 形态 + Service/Provider）│
│  Native 侧（libvlitecore64.so）                                               │
│    · ByteHook 内联 Hook：open/openat/fopen/fstat/stat/read/write/execve…       │
│    · __system_property_get 拦截（改机/属性伪装）                               │
│    · libloader + libpreload：往目标进程注入前置载荷                            │
└───────────────▲──────────────────────────────────────────┬───────────────────┘
                │ 虚拟组件 → Stub 组件 的重定向              │
┌───────────────┴──────────────────────────────────────────▼───────────────────┐
│ ③ 预置生态层（assets/preset_apps，安装进容器，宿主不装）                        │
│                                                                              │
│   com.google.android.gms      = microG 改造版  25.09.52-gbox-0920            │
│   com.android.vending.mgc     = microG Companion 改造版 40.2.48-gbox-0708     │
│   com.android.vending         = 真正的 Google Play 商店 40.0.13               │
│   com.gbox.android.helper     = GBox 伴生壳（凭据选择器/浏览器/文件选择）        │
│                                                                              │
│   以及用户自己装进来的任意 App（微信/YouTube/游戏…）                            │
└──────────────────────────────────────────────────────────────────────────────┘
```

**【已证实】** 三层都在同一个 APK 里：`com.gbox.android` 是外壳，`com.vlite.sdk` 是买来/自研的容器 SDK，`assets/preset_apps` 是随包分发的“Google 环境”。

---

### 2. 运行期进程拓扑

| 进程 | 数量 | 角色 |
|---|---|---|
| `com.gbox.android`（主进程） | 1 | UI、容器 Server（VAMS/VPMS）、账号服务、Provider |
| `:pushservice` | 1 | 华为推送/保活 |
| `:vlapp01` … `:vlapp64`（十六进制 01–64） | 100 | **一个 App 一个进程槽位**；每个进程内被注入容器 Client 侧代码，加载该 App 的 dex 与 Application |
| `com.gbox.android.helper`（独立包） | 0–1 | 容器内 App 需要“选账号/选文件/开网页”时由宿主拉起 |

要点 **【已证实，来自 Manifest】**：

- 槽位是**固定 100 个**，不是动态生成：`ComponentProxyStubs$Activity01..64` × 8 种形态 + `Service01..64` × 5 种 + `ContentProvider01..64`，共 909 activity / 325 service / 125 provider。
- 每个槽位一个 `:vlappXX` 进程名，系统侧看到的是“宿主的 Stub 组件跑在宿主的进程里”，而不是“一个没安装的 App 在跑”。
- 32/64 位问题：宿主只带 `arm64-v8a` 和 `armeabi-v7a` 两套 so，`libvlitecore32/64` 同名双份 → **同一个 APK 同时支持 32 位与 64 位虚拟 App**（VirtualApp 当年要靠“主包+插件包”两个 APK 才做到）。

---

### 3. 一次“点开容器内 App”的完整时序

```
用户点图标
  │
  ├─(1) 宿主 MainActivity/ShortcutLaunchAppActivity → vlite 门面(lcom/vlite/sdk/a) 
  │       launchApp(userId, pkg) → server 侧查安装登记（package.ini/缓存）
  │
  ├─(2) 选一个空闲槽位 slot(01..64)，分配 :vlappXX 进程
  │       → 启动宿主 Stub 组件 ComponentProxyStubs$ActivityNN（带 intent extra: 目标组件）
  │
  ├─(3) :vlappXX 进程启动 → 注入 Client 侧：
  │       libloader/libpreload 先加载 → libvlitecore 装 ByteHook（IO/属性/exec）
  │       → InstrumentationProxy 就位 → 建 PackageInfo/Context/ClassLoader
  │
  ├─(4) Stub Activity 在 onCreate 前把 Intent 里的“目标组件”还原成虚拟组件
  │       → new 出真实 Activity 类（来自虚拟 App 的 dex）→ 用宿主的 Context 包装后 callActivityOnCreate
  │
  ├─(5) 虚拟 App 运行中每次调系统服务：
  │       IActivityManager / IPackageManager / IAppOps / IUserManager / IAccountManager /
  │       ILocationManager / IConnectivityManager / INetworkScoreService / IWifiManager …
  │       → 被 servicehook 动态代理截获 → 把“虚拟包名/虚拟 uid”改写成“宿主包名/宿主 uid”
  │       → 系统处理完 → 再把返回值里的宿主信息还原成虚拟信息
  │
  ├─(6) 虚拟 App 访问 /data/data/<自己>、/sdcard/… 等绝对路径：
  │       → libvlitecore 的 open/openat/stat/fopen 等 Hook 把路径重定向到容器目录
  │         /data/data/com.gbox.android/virtual/<user>/<pkg>/…
  │
  └─(7) 退出：Stub Activity finish → 槽位回收；进程按策略保活或杀掉
```

**【已证实】** 步骤 (1)(2) 的组件形态、(3) 的 `InstrumentationProxy` 存在、(5) 的 7 组 Hook 目录、(6) 的 native Hook 符号都在产物里；步骤 (4) 的“Intent 还原”是 VirtuallApp 系引擎的标准做法，本样本的 `proxy/i.java`（全部 Activity Stub 的父类）与 `application/*` 生命周期类即承担此事 **【推断：方法级细节需在 03 中确认】**。

---

### 4. “Google 环境”是怎么拼出来的

GBox 的目标：让**没装 GMS 的手机**上，容器里的 App 以为自己在有 Google 服务的机器上。它用了四块拼图：

```
        ┌──────────────────────────── 容器内 ────────────────────────────┐
        │                                                                │
用户账号 │  com.google.android.gms  (microG 改造版)                        │
   │    │    ├─ 提供 GMS 的 Binder 服务（GoogleServices/…）               │
   ├───▶│    ├─ 提供 AccountManager 的 authenticator（账号类型 com.google）│
   │    │    └─ 用真实 Google 账号做 OAuth（拿 token 走 Google 服务器）     │
   │    │                                                                │
   │    │  com.android.vending.mgc (microG Companion)                     │
   │    │    └─ 冒充“Play 商店的配套包”，提供 microG 的设置/自检 UI         │
   │    │                                                                │
   │    │  com.android.vending (真 Play 商店 40.0.13)                      │
   │    │    └─ 需要“GMS 存在 + 版本够高 + 签名是 Google 的”                │
   │    │                                                                │
   │    │  com.gbox.android.helper                                        │
   │    │    └─ 凭据选择器/浏览器/文件选择（容器内 App 拉不起系统 UI 时兜底）  │
   └────┴────────────────────────────────────────────────────────────────┘
                              ▲
                              │ 容器提供三件“伪造”
        ┌─────────────────────┴──────────────────────────────────────────┐
        │ A. 包与版本伪造：PackageManager 应答表把 com.google.android.gms    │
        │    报成 versionCode 250952077 且置 FLAG_SYSTEM（“系统应用”）       │
        │ B. Binder 身份伪造：gms/proxy/* 在 transact 前后改写调用方 uid/pid │
        │ C. 权限伪造：容器自实现 IPermissionChecker，按“短信族 / 危险权限”   │
        │    两张表决定「真问系统 / 伪造授予 / 直接拒绝」                     │
        └────────────────────────────────────────────────────────────────┘
```

**【已证实】** 三件套的包名/版本/内容（见 01 §2.3）、`com.vlite.sdk.gms.proxy` 的 Binder 身份改写（`Binder.clearCallingIdentity()` + `restoreCallingIdentity(uid<<32|pid)`）、`client/virtualservice/accounts/*` 与 `client/hook/service/credential/*` 的存在、`CheckEnvProvider("com.gbox.android.check_env")` 供 microG 反查宿主、`pm/y.java` 给三件套置 `FLAG_SYSTEM`、`permission/b.java` 的权限分流表。

**【已证实，宿主侧】** `com.gbox.android.components.CustomAuthenticationService`、`WhatsAppAuthenticationService`（`AbstractAccountAuthenticator` 子类）与 `components/h.java`（62 个方法，实现 `IAccountManagerResponse.getAuthToken` 等）说明：**GBox 自己实现了一套 AccountManager 服务端**，用于把“容器的账号请求”接到 microG/宿主。

**【重要修正】** 常见说法是“GBox 全局伪造 Google 签名”。实测：**Play 商店并不校验 GMS 签名**，GBox 只在极少 SDK（如华为地图 `MapClientIdentify.cregisterIdentity`）的调用栈上定向替换 `PackageInfo.signatures`。真正让 Play 工作的是「假版本号 + FLAG_SYSTEM + 服务应答 + 账号服务 + Binder 身份改写」这五件事。

---

### 5. 与 VirtualApp 系引擎的关系（重要，影响复刻选型）

本样本的架构与 VirtualApp（VA）高度同源，但明显是**自研/深度改造版**，特征差异：

| 维度 | VirtualApp 开源版(2017) | GBox/vlite（本样本） |
|---|---|---|
| 组件槽位 | 少量 Stub，按需扩展 | **固定 100 槽位 × 8 形态**，Manifest 里写死 |
| 命名 | `:p0..:p99`、`StubActivity` | `:vlapp01..:vlapp64`、`ComponentProxyStubs$Activity01` |
| Native Hook | 自研 io hook（`libva++`） | **ByteHook(bhook) + bytesig**，且带 `libloader`/`libpreload` 注入链 |
| Hook 框架 | 反射 + 动态代理 | `servicehook/` 独立框架（before/after 拦截 + 结果对象 `h`） |
| 多用户 | 支持 | 支持（`virtual/<user>/<pkg>`） |
| GMS 支持 | 商业版宣称支持 | **专门一层 `gms/`：Binder 身份代理 + 字符串加密白名单** |
| 账号 | 弱 | **宿主自建 AccountManager 服务** + helper 凭据选择器 |
| 混淆 | 无/轻 | 控制流平坦化 + 两套字符串加密 + 类名 `p000.*` |

结论：**不要试图“照抄”它的代码结构，要照抄它的工程决策**（固定槽位、Binder 身份改写、包/签名伪造、账号服务自建、native IO 重定向 + bhook）。

---

### 6. 关键设计决策与理由（复刻时可直接复用）

| 决策 | 理由 | 代价 |
|---|---|---|
| 虚拟 App 不安装进系统，只登记在容器内 | 免安装、免权限、可多开、可完全控制 | 需要伪造 PMS/AMS 全链路 |
| 每个 App 固定一个进程槽位（100 个） | 组件必须在 Manifest 里声明，且要能按形态（横竖屏/PIP/对话框）区分 | Manifest 巨大（909 activity），启动稍慢 |
| 宿主 `targetSdk 28` | 规避 Android 10+ 的分区存储/后台启动/包可见性等限制；容器内 App 的 targetSdk 照旧 | 上架新系统需要豁免说明 |
| microG 冒充 GMS 并改版本号 | 让 Play 商店/第三方 SDK 的版本检查通过 | 需长期跟进 microG 与 Google 版本号 |
| 真 Play 商店 + 自研下载管线 | Play 商店提供“浏览/购买/评价”，自研管线提供“免 Google 账号也能下” | 需自行实现 Play 协议客户端（见 05） |
| 预置包随宿主 APK 分发（106 MB） | 首次启动即可用，无需联网下载 | 安装包巨大（118 MB） |
| 宿主自建 AccountManager 服务 | 容器内 App 用 `AccountManager` 拿 Google token 时无需真实系统账号 | 要处理 token 缓存/失效/多账号 |
| 独立 helper 包 | 处理“容器内 App 拉起系统 UI”（选文件、选账号、开网页） | 多一个包要装 |

---

### 7. 数据流：一条 token 的旅程（示例）

```
容器内 YouTube
   │ AccountManager.getAuthToken(account="me@gmail.com", type="oauth2:...")
   ▼
容器 AccountManager 虚拟服务 (client/virtualservice/accounts)
   │ 转发到宿主
   ▼
宿主 CustomAuthenticationService / components/h.java  (IAccountManagerResponse)
   │ 找 microG 的 authenticator（com.google.android.gms 的 AuthService）
   ▼
microG (com.google.android.gms 虚拟包)
   │ 用账号 refresh_token 换 access_token（HTTPS → accounts.google.com）
   ▼
返回 token → 容器还原 → 交给 YouTube
```

**【已证实】** 各环节类都存在；**【推断】** 具体转发路径（是否经宿主主进程中转、是否直接同进程 binder）需在 04 中给出方法级证据。

---

### 8. 本章结论（给复刻者的 5 句话）

1. 它不是“虚拟机和 GMS 的简单拼装”，而是**四层伪造**：组件伪造、系统服务伪造、文件系统伪造、身份/签名伪造。
2. 真正的技术难点不在容器（开源方案可替代），而在**让 Play 商店与第三方 SDK 相信 microG 就是 Google 的 GMS**。
3. 商业上最值钱的部分是**预置包组合 + 版本号策略 + 下载管线**，这些恰好是最容易用开源组件替代的部分。
4. 因此“开源仿制”应走**自研容器（或宽松许可基座）+ 官方 microG + 开源商店客户端（Aurora）**的路线，而不是复刻它的取证级细节。
5. 必须自建的三样东西：`PackageManager/ActivityManager/Binder 身份` 三类 Hook 的正确性、账号桥、以及一个可持续维护的“GMS 版本兼容层”。

---


# 第三部分 容器内核 vlite

> 对象：`com.vlite.sdk`（约 3,000 类）+ `libvlitecore32/64.so` + `libloader` + `libpreload`。
> 结论先行：它是一个**进程级容器**（VirtualApp 同代技术），核心是“组件代理 + 系统服务 Hook + native 路径重定向 + 身份伪造”四件事；GBox 在此之上加了 `gms/` 与账号桥（见 04）。

---

### 1. 启动与初始化

#### 1.1 门面

| 类 | 作用 | 证据 |
|---|---|---|
| `com.vlite.sdk.a` | 对外 API 实现的**总门面**（532 行，方法 A–Z 全覆盖），全部转调 `p000.*` / `server.*` / `client.*` | `a.java` 中 `A()`→`client/customservice/device/a.d()`、`E()`→`p000.l0.G()`、`I()`→`p000.i6.h().l()` |
| `com.vlite.sdk.c` | 门面接口（`A`–`Z` 抽象方法 + `a..` 小写方法） | `public class a extends com.vlite.sdk.g implements ...` |
| `com.vlite.sdk.g` | 门面抽象基类 | 同上 |
| `com.vlite.sdk.i` | 初始化/环境判断入口：`i.m()` 判断“当前是否容器子进程”，`i.c()` 返回容器 Context，`i.d()` 主线程 Handler | `context/i.java` 内字符串 `getInstrumentation`、`getApplicationThread`、`mMainThread` |

典型调用形态（反编译自 `a.java`）：

```java
public void C(com.vlite.sdk.application.e eVar) { com.vlite.sdk.p000.p.h(eVar); }      // 注册生命周期回调
public com.vlite.sdk.application.l E() { return com.vlite.sdk.p000.l0.G(); }         // 取 Activity 栈管理
public ResultParcel J(String pkg, UnInstallConfig cfg) { return p000.c0.h0().f0(pkg, cfg); } // 卸载
public void O(String host, String ip, int a, int b) {                                 // 网络拦截
    if (i.m()) { if (q.a(host)) Native.addBlockedInet6Address(host, ip, a, b);
                 else Native.addBlockedInetAddress(host, ip, a, b); }
}
```

**要点**：容器能力是“进程内注入”的——所有 Hook 只对 `i.m()==true`（容器子进程）生效，宿主主进程不装 Hook，降低自身风险。

#### 1.2 配置对象

| 类 | 内容 |
|---|---|
| `com.vlite.sdk.model.ConfigurationContext` | 容器全局配置（由宿主构造后传入，`a.B(ConfigurationContext, boolean)`） |
| `com.vlite.sdk.model.PackageConfiguration` | 单个虚拟包的安装配置（`a.P()`） |
| `com.vlite.sdk.model.DeviceEnvInfo` | 设备环境信息（`a.A(DeviceEnvInfo, boolean)` → `client/customservice/device/a.d().e(...)`） |
| `com.vlite.sdk.compat.LiteCompatibility` | 兼容开关（行为降级），带 `BehaviorChangeDelegate` / `Callbacks` |

#### 1.3 native 库加载（有意思的细节）

`com.vlite.sdk.jni.Native` 的静态块自己处理 `extractNativeLibs=false` 的情况：

```java
boolean z = Build.VERSION.SDK_INT < 23 || (applicationInfo.flags & 0x10000000) != 0; // FLAG_EXTRACT_NATIVE_LIBS
if (z) { System.loadLibrary("vlitecore"); }
else {   // 不自动解压时，自己从 APK 里抠出 libvlitecore.so / libloader.so 到 dataDir/lib{64} 再 load
    extract(applicationInfo.sourceDir, new File(dir, "libvlitecore.so"));
    extract(applicationInfo.sourceDir, new File(dir, "libloader.so"));
    System.load(new File(dir, "libvlitecore.so").getAbsolutePath());
}
```

原因：宿主若把 `android:extractNativeLibs` 设为 false（减小安装体积的常见做法），`System.loadLibrary` 找不到 so；容器必须自己解压。**复刻时这是个必踩的坑**。

---

### 2. 安装模型

| 概念 | 实现 |
|---|---|
| 虚拟包 | 不调用系统 `pm install`；只在容器登记表里记录（`package.ini`/json 式），dex 从 `base.apk` 直接加载 |
| 虚拟 uid | 从 10000 起分配，仅用于 `getCallingUid`/Binder 身份伪造，不是 Linux uid |
| 虚拟数据目录 | `/data/data/<host>/virtual|container/users/<userId>/<pkg>/…`（具体目录名见 03 §7 与 04 证据） |
| 多用户 | `userId` 维度隔离：同包在不同 user 下各有独立数据与 uid |
| 槽位 | 运行期把 `(userId, pkg)` 绑定到 `:vlapp0X` 进程与一组 Stub 组件 |

实际安装入口（宿主侧）是 `a.J(pkg, UnInstallConfig)`（卸载）与门面里对应的安装方法，均转发到 `p000.c0.h0()`（安装服务）。安装服务负责：解析 APK（含 splits）、校验签名、解压 so、写登记、分配 uid。

---

### 3. 组件代理（核心机制）

#### 3.1 Stub 家族（Manifest 里写死）

```
ComponentProxyStubs（1200 个空壳类 = 12 族 × 100 槽位）
├── Activity01..64            普通
├── ActivityPortrait01..64    竖屏
├── ActivityLandscape01..64   横屏
├── ActivityPIP01..64         画中画
├── ActivityPIPPortrait/Landscape01..64
├── ActivityDialog01..64      对话框主题
├── ActivityDialogLandscape01..64
├── Service01..64             (StubService)
├── ForegroundService01..64   (StubService)
├── TelecomService01..64      (TelecomStubService)
└── ContentProvider01..64     (StubContentProvider)
```

Manifest 实际声明：**909 activity / 325 service / 125 provider / 19 receiver**（stub 占 800/200/100，其余为业务与第三方 SDK）。

- 每个 Stub 类体是空的：`public static final class Activity01 extends com.vlite.sdk.proxy.i {}`（见 `proxy/ComponentProxyStubs.java`，113 KB 全是这种空类）。
- 基类 `com.vlite.sdk.proxy.i` 只做一件事：

```java
public abstract class i extends android.app.Activity {
    public void onCreate(Bundle b) {
        super.onCreate(b);
        if (!LiteCompatibility.r()) return;   // 兼容判断
        finishAndRemoveTask();                // 不满足条件则立刻结束
    }
}
```

说明：**真正的业务 Activity 不是这个 Stub 实例**——Stub 只是让 AMS 通过校验的“壳”，真实 Activity 由 `Instrumentation` 层替换（见 3.3）。

- Service 侧：`com.vlite.sdk.proxy.StubService` 是虚拟 Service 的基类，内部有
  `Map<String, b> d`（虚拟组件 → Binder 工厂）与 `interface b { Binder a(Binder, String); }`，并通过广播（`StubService$a`，`onReceive` 里 `post` 到主线程）驱动远程 Service 的启停。

#### 3.2 组件重定向

| 虚拟组件 | 宿主替身 | 关键点 |
|---|---|---|
| Activity | `ActivityNN` + 形态变体 | Intent 里塞入真实 ComponentName，启动后由客户端还原 |
| Service | `ServiceNN` / `ForegroundServiceNN` | `bindService` 返回的 Binder 需要包一层（见 04 的 Binder 身份改写） |
| ContentProvider | `ContentProviderNN` + `ContentProviderProxy` | Provider 的 `query/insert/...` 转发到虚拟 Provider 实现 |
| BroadcastReceiver | 动态注册 + `PendingReceiverProxyStub` | 静态广播需要容器代收再分发 |
| PendingIntent | `PendingActivityProxyStub` / `PendingServiceProxyStub` / `PendingReceiverProxyStub` | 虚拟 App 的 PendingIntent 换成宿主的，触发时再还原 |
| JobService | `ProxyJobService` / `JobServiceProxyStub` | JobScheduler 任务虚拟化 |
| 通知监听 | `NotificationServiceStub` | 容器统一管理通知 |

#### 3.3 类加载与生命周期

- `com.vlite.sdk.application.InstrumentationProxy` 实现 `Instrumentation` 的**全量委托**（`callActivityOnCreate/Pause/Resume/Stop/Destroy/NewIntent/SaveInstanceState/...`，逐个转发给 `this.a`）。
- `com.vlite.sdk.client.hook.service.app.InstrumentationLiteApp`（49 KB）覆盖 `execStartActivity`（从字符串 `execStartActivity` 可证），负责把“启动虚拟组件的请求”改写成“启动宿主 Stub 的请求”。
- `com.vlite.sdk.client.hook.service.app.b`（51 KB）与 `g`（20 KB）负责替换 `ActivityThread.mInstrumentation` / `mMainThread` 等字段（`context/i.java` 里出现 `mMainThread`、`mPackageInfo`、`sPackageInfoCache`、`sApplicationInfoCache` 等字段名字符串，说明是**反射替换 + 缓存伪造**）。
- `p000.v2` / `p000.d4` 里出现 `DexClassLoader`/`PathClassLoader` 构造，说明虚拟 App 的 dex 由容器用自己的 ClassLoader 加载。

#### 3.4 Context/资源伪造

`com.vlite.sdk.context.*`（47 个类）+ `context/systemservice/*`（20+ 个）负责：

- `getPackageName/getOpPackageName` → 虚拟包名
- `getFilesDir/getCacheDir/getDir/getDatabasePath` → 虚拟目录
- `getResources/getAssets/getTheme` → 虚拟包资源（`Resources` 由 `AssetManager.addAssetPath` 注入虚拟 APK）
- `getSystemService(...)` → 返回包装后的系统服务（Hook 入口）
- `getPackageManager()` → 返回 `pm` Hook 后的 PM

---

### 4. 系统服务 Hook

#### 4.1 通用框架（`com.vlite.sdk.servicehook`）

```java
public class a {                                   // InvocationHandler 基类
    public Object a(Object obj, Method m, Object[] args) { ... }   // 统一入口：先 d() 前置，再原调用，再 g() 后置
    public boolean d(Object o, Method m, Object[] a, h result) {...} // 前置拦截：可改写 args / 直接返回
    public Object g(Object o, Method m, Object[] a, Object ret) {...} // 后置拦截：可改写返回值
}
public final class h { Object a; Throwable b; }     // 结果容器（值或异常）
```

配套：`servicehook/utils/*`（Binder 包装/解包）、`servicehook/media/*`（MediaSession 代理）。

#### 4.2 七组 Hook（`client/hook/service/`）

| 组 | 关键文件（体积） | 目标与内容 |
|---|---|---|
| `am` | `c.java`(303 KB)、`f.java`(101 KB)、`e.java`(60 KB)、`a.java` | `IActivityManager`/`IActivityTaskManager`：startActivity、bindService、registerReceiver、PackageInstaller 会话、通知/角标、剪贴板（字符串证据：`migrateExtraStreamToClipData`、`notificationNum`、`badgenumber`、`topActivityInfo`） |
| `pm` | `a.java`(168 KB)、`d.java`(56 KB)、`e.java` | `IPackageManager`/`IPackageInstaller`：getPackageInfo、resolveIntent、queryIntent*、install session（字符串证据：`openSession/createSession/getStagedSessions/setPermissionsResult/updateSessionAppIcon/mInitiatingPackageSigningInfo`） |
| `app` | `InstrumentationLiteApp`(50 KB)、`b.java`(51 KB)、`g.java`(20 KB) | `Instrumentation`/`ActivityThread` 字段替换、`execStartActivity` |
| `system` | `a.java`、`b.java` | 杂项系统服务（Settings/Storage 等） |
| `wifi` | `c.java`(17 KB) 等 4 个 | `IWifiManager`（扫描结果/连接信息伪造，配合地区伪装） |
| `network_score` | `a.java` | `INetworkScoreService`（Android 8+ 网络评分服务，不 hook 会崩） |
| `recovery` | `a.java` | 崩溃/恢复兜底（Hook 失败回滚） |
| `credential` | `a.java`(56 KB) | Credential Manager / 凭据提供者虚拟化（配合 helper 的 `CredentialSelectorActivity`） |

> 说明：这些类的**方法体被控制流平坦化**（大量 `i % 2` 不透明谓词、`throw null` 分支），方法名与参数在运行期通过反射按 AIDL 方法名分发。因此“覆盖了哪些方法”无法从源码逐条读出，只能按上述字符串与类名归纳。

#### 4.3 典型改写手法

```java
// 从 c.java 的 b(...) 子类可见（伪代码还原）
Object b(Object proxy, Method method, Object[] args) {   // 前置
    p000.b8.l(args);          // ① 统一改写 args：把虚拟包名/uid 换成宿主
    return super.b(proxy, method, args);                 // ② 调原服务
}
// 后置：把返回值里的宿主信息还原成虚拟信息（如 PackageInfo 的 packageName/uid）
```

`p000.b8.l(Object[])` / `x(Object[])` 等就是“参数改写表”的实现（32 个下标常量说明按方法索引访问参数）。

---

### 5. native 层（libvlitecore）

#### 5.1 技术选型

- **ByteHook（`bhook`）** 做内联 Hook：导出符号 `bytehook_init/bytehook_hook_single/bytehook_hook_all/bytehook_unhook/bh_core_*`、`bytesig_*`（信号页保护）。
- 依赖 `liblog/libm/libdl/libc`，导入 `mprotect/mmap/dl_iterate_phdr/android_dlopen_ext/__system_property_get/prctl`。
- `libloader32/64.so`（64 KB）：极简 ELF，导入 `__libc_init/dlopen/dlsym/getenv/__register_atfork` → **在目标进程被 dlopen 前抢先执行**的加载器。
- `assets/libpreload32/64.so`（120/176 KB）：预加载载荷，导入 `_start_thread/_syscall`，无 JNI 导出 → 纯 C 运行的注入体。

#### 5.2 Java 侧 native API 全表（`com.vlite.sdk.jni.Native`）

| 方法 | 作用 |
|---|---|
| `start_iobox / start_iobox_with_error(String, String)` | 启动 IO 重定向引擎（“io box”），返回错误码 |
| `start_fp / start_fp_with_arr(String, String, boolean, int[, String[]])` | 路径映射（“fp”=file path？），支持数组批量 |
| `do_redirect(String, String)` / `query_redirect_path(String)` / `query_re_redirect_path(String)` | 增加/查询/反查重定向 |
| `addFilterPath(String)` / `addNeedRevertPath(String)` / `dont_redirect(String)` / `dont_allow_access(String)` | 过滤、需要还原、禁止重定向、禁止访问 |
| `addNativeProp(String, String)` / `addAllowedPropKey(String)` / `addBlockPropKey(String)` | **属性伪造/白名单/黑名单**（`__system_property_get` 拦截） |
| `addBlockedInetAddress / addBlockedInet6Address(host, ip, mask, ?)` / `remove...` | **网络地址拦截**（阻止虚拟 App 访问指定地址，如内网/回环） |
| `setPidSelfUid(int, int)` / `getPidSelfUid(int)` | **伪造 `/proc/self` 的 uid 表现** |
| `mapPidSelfFile(String, boolean)` | **伪造 `/proc/self/<file>`**（maps/status/cmdline 等），反检测用 |
| `setHookProcMaps(boolean)` / `setFidaHookEnabled(boolean)` / `setAEnable(boolean)` | 隐藏 Hook 痕迹 / 开关 |
| `registerAudioRecordCallback / registerAudioTrackCallback(String)` | 音频采集/播放回调（用于按应用控制录音） |
| `getBhookApi()` | 取 ByteHook 的 C API 指针（Java 侧可直接调 native hook） |
| `ishk()` / `s_state(int)` / `mark()` | 状态与“标记方法”（配合 `NativeCallback.getMkArtMtd()` 拿 ArtMethod 指针做 Java 方法 inline hook） |
| `dont_allow_access` / `do_redirect`（private） | 内部使用 |

**这条 API 表说明 GBox 的 native 层不只做 IO 重定向，还做属性伪造、网络隔离、`/proc` 伪造、Hook 隐藏**。后三项属于“反检测”能力，**OpenGBox 明确不实现**（见 10 §3）。

#### 5.3 `NativeCallback.getMkArtMtd()`

```java
public static long getMkArtMtd() {
    return reflect.m.getLongField(reflect.m.findMethodBestMatchNotAuto(Native.class, "mark", new Class[0]), "artMethod");
}
```

用途：把 `Native.mark()` 的 `ArtMethod*` 交给 native，native 在该方法上做 inline hook —— 这是“Java 方法 native hook”的入口（可绕过 Java 层 Hook 框架被检测的问题）。

---

### 6. 隔离模型

| 维度 | 手段 |
|---|---|
| 文件 | native 路径重定向到 `users/<id>/<pkg>/`；`dont_allow_access` 拒绝越界路径（防穿越） |
| 进程 | 每 App 一个 `:vlappXX`，`Process.myPid()` 伪造为虚拟 pid（Binder 身份改写） |
| uid | 虚拟 uid + `setPidSelfUid` |
| 组件 | 不导出任何虚拟组件；宿主 Stub 代跑 |
| 网络 | `addBlockedInetAddress` 阻断内网/回环（防止虚拟 App 探测宿主所在局域网） |
| 属性 | `addNativeProp` 覆盖 `ro.*`、`Build` 字段 |
| 账号 | 虚拟 AccountManager（见 04） |

---

### 7. 兼容层

`com.vlite.sdk.compat`（21 个类）+ `LiteCompatibility`：

- ROM 判定：`compat/c.java` 里出现 `harmony`、`flyme`、`samsung`、`getOsBrand` → 针对鸿蒙/Flyme/三星做行为降级。
- 版本分档：`p000.*` 中大量按 `Build.VERSION.SDK_INT` 分支（Android 5–15 全覆盖）。
- Hook 失败回滚：`client/hook/service/recovery/a.java`。

---

### 8. 复刻取舍（本章最重要的一段）

| GBox 能力 | 复刻必要性 | 说明 |
|---|---|---|
| 100 槽位 Stub 家族 | ✅ 必须（可减到 8–16 槽位起步） | 组件必须在 Manifest 声明 |
| 7 组系统服务 Hook | ✅ 必须 | 先做 am/pm/app，再补 system/wifi/network_score |
| Instrumentation/ActivityThread 替换 | ✅ 必须 | 生命周期与启动的基础 |
| native IO 重定向 | ✅ 必须 | 否则写死路径的应用全崩 |
| 属性伪造（`ro.*`） | ✅ 需要（有限） | 只做“一致性”，不做“反检测” |
| `/proc` 伪造、Hook 隐藏（`mapPidSelfFile`/`setHookProcMaps`/`setFidaHookEnabled`） | ❌ 不做 | 属反检测，触碰合规红线 |
| 网络地址拦截 | ⚠️ 可选 | 做“阻止访问宿主内网”即可，不做流量劫持 |
| 音频回调 | ⚠️ 可选 | 按需（录音权限管控） |
| 兼容层（鸿蒙/Flyme/三星） | ✅ 必须（分档做） | 国内 ROM 差异是稳定性主因 |
| 100 槽位 → 动态扩容 | ⚠️ 后续 | 首版固定 16 槽足够 |

---

### 9. 逐行核对的补充细节（可直接指导实现）

以下来自对 `p000/j1.java`、`client/k.java`、`servicehook/e.java`、`proxy/*` 的逐行核对，均为已证实：

#### 9.1 SDK 身份与初始化

| 项 | 值 |
|---|---|
| SDK 版本 | `versionCode=110112409`、`versionName="1.1.0-beta11-gbox-24.09"`（`com/vlite/sdk/b.java`） |
| 初始化入口 | `BaseMainApplication.attachBaseContext()` → `com.vlite.sdk.i.o(base, …)`；`onCreate()` → `i.s(this)` |
| 门面方法 | `i.o/s/c/e/n/j/h/r`（`i` 才是 SDK 门面；`c` 是 112 方法的契约接口，`g` 抽象基类，`a` 客户端实现，`f` 服务端实现） |
| 代码规模 | `com/vlite/**` 共 **1021 个 java 文件** |

#### 9.2 进程判定与槽位编码

```java
// context/i.s()：4 位 flag 判进程
1 = 主进程；2 = 服务端进程；4 = 匹配 :vlapp[A-Fa-f0-9]+$；0 = 未知
// proxy/e.java：一个 int 同时承载 userId 与 stub 序号
j(userId, idx) = userId * 100000 + (idx % 100000);
```

Manifest 声明了 **103 个进程名**（`com.gbox.android`、`:pushservice`、`:vlapp01..:vlapp64`）。

#### 9.3 组件映射协议（Intent 里塞什么）

- 目标组件：`ComponentName.flattenToString()` 放进 **`Intent.type`**（不是 extra，避免被应用读取）。
- 其他参数：`ServiceInfo/ActivityInfo`、`intent`、`user_id`、`bind_key`、`conn(IServiceConnection)` 走 extra。
- action：`start_service` / `stop_service`。

#### 9.4 进程引导与控制通道

```
:vlappXX 进程启动
  → StubContentProvider.call("_stub_init_process_")   // 回传 client binder
  → client.k.initClient(bundle)                       // 客户端初始化
  → "_stub_preheat_process_"                          // 仅预热（只上报 binder）
宿主侧控制通道（非 AIDL）：
  content://<host>.vlite.provider  →  call("connect_provider")  →  拿到 server/j 接口
```

#### 9.5 Service 生命周期路径（精确到方法）

```
StubService.onBind()
  → 校验 getVirtualClientProcessName() 与 userId/conn
  → client.virtualservice.g.d 取/建 ServiceRecord
  → client.k.createService() 反射实例化 guest
  → setExtrasClassLoader
  → guest.onBind()
  → proxy/b.a() 或 gms.proxy.k 包装 Binder 返回
```

#### 9.6 类加载：借宿主的 LoadedApk，而不是自己 new DexClassLoader

```java
client/k.getClassLoader()
  → reflect.android.app.p0.getClassLoader()        // = LoadedApk.getClassLoader()
  → 有 split 时走 getSplitClassLoader(name)
前提：APK 已被复制成  <dataDir>/_root/data/data/<pkg>-<md5(pkg+userId)>/base.apk
```

运行时还做了三处“降级”（为了兼容老应用的渲染/行为）：

```java
VMRuntime.setTargetSdkVersion(guest);                       // FB 系 orca/katana 强制 28
new Resources(..., CompatibilityInfo);                      // 注入 LoadedApk.mDisplayAdjustments
Canvas.setCompatibilityVersion(26);
```

#### 9.7 Hook 的安装方式（不是纯动态代理）

```
servicehook/g  Binder 包装器（queryLocalInterface 返回动态代理，onTransact 透传）
servicehook/e  把 hook 后的 Binder 直接写进 ServiceManager.sCache（e.java:107），
               并回填对象里的 sService / mService 字段
servicehook/i  InvocationHandler（按方法名分派）
servicehook/h  返回值/异常容器
```

注册总入口 `p000/j1.java`（1550 行，`extends servicehook.e`），共 **97 处** `servicehook.e.f/n/g(...)`。
命名 handler 只有 11 个（`client/hook/service/{app/g, am/e, pm/d, pm/e, wifi/b, wifi/c, network_score/a, recovery/a, system/a, system/b, credential/a}`），其余 86 个在 `p000.*`。

覆盖的关键接口：`IActivityTaskManager`、`IActivityManager`、`IPackageManager`(2 处)、`IAppOpsService`、`IAccessibilityManager`、`IUserManager`、`ILocationManager`(2)、`IAccountManager`、`IConnectivityManager`、`INetworkScoreService`、`IStorageManager`、`INotificationManager`、`ICredentialManager`、`IPhoneSubInfo/ITelephony/ISub/IHwTelephony`、`IAppIntegrityManager`、`IDeviceIdentifiersPolicyService`、`IPermissionChecker`、`vivo.app.security.IVivoPermissionService`。

#### 9.8 影子文件系统布局

```
<dataDir>/_root/
├── data/{data,user,user_de,system,system_ce,system_de,internal_app,self_app,config}
├── sdcard/Android/{data,obb,media}
├── tmp/ media/ session_N/ users/0/ PID_SELF/ vmb/
单包目录名 = <pkg> + "-" + base64(md5(pkg + userId))
dex 产物   = oat/arm64/base.odex（server/virtualservice/pm/Dex2OatManager）
```

IO 重定向编排（`client/k.R0(pkg)`）：

```
Native.k() 建目录映射（/data/data/<pkg>、/data/user/0/<pkg>、/data/user_de/0/<pkg>、gsf/gms 特判）
  → Native.e() 建豁免（lib 目录）
  → 枚举外部存储根的 Android/{data,obb,media}
  → 应用 IORedirectRule
  → Native.i(pkg)（start_fp）
  → Native.b(stubId)（一次性 do_redirect + start_iobox_with_error），返回码≠0 视为致命
```

#### 9.9 自造 app_process 链

- `assets/libpreload64.so` 是 **AOSP `prelinker64`**（`.interp=/system/bin/linker64`、`.gnu_debuglink="prelinker64"`），只导入 `malloc/calloc/realloc/free`。
- `libloader64.so` 只有 `__PREINIT_ARRAY__/__INIT_ARRAY__/__FINI_ARRAY__` 导出 + `__libc_init/dlopen/dlsym/getenv`，**是 app_process 的形状**，且硬编码 `/data/data/com.gbox.android/vmb/libpreload64.so`。
- Java 侧 `context/n.a()` 把 assets 解压到 `<dataDir>/vmb/` 并 `setExecutable(true)`，仅服务端进程调用。

#### 9.10 设备信息模型

`model/DeviceEnvInfo` 字段：`androidId / deviceId / serialNo / wifiMac / bluetoothMac / iccId / systemProperties / buildFields / defaultWebViewUserAgent`。
GBox 通过 `DeviceOverrideImpl`（宿主注入的 listener）填这些值 —— **这就是“机型/地区”设置最终落地的位置**。

#### 9.11 配置双层

| 配置 | 字段（节选） |
|---|---|
| `ConfigurationContext` | `isolatedHost`、`useInternalSdcard`、`packageBlacklist/Whitelist`、`disableHostProviderAuthorities`、`ioRedirectRules`、`maxPreheatProcessCount`、`timelessAccountTypes`、`subscribeEventTypes`、`keepPackageSessionCache` |
| `PackageConfiguration` | 9 个扩展点类名（生命周期回调、Intent 拦截、通知拦截、设备覆盖、Provider 黑名单等） |

#### 9.12 反检测能力（复刻时明确不抄）

`client/k.java:1350-1410` 对**按包名点名**的应用开启 `Native.setHookProcMaps(true)`（日志里出现 BPI / db / pwcc / rcbc / hanpass / postbank 等银行/支付包），用于隐藏 hook 痕迹、伪造 `/proc/self/maps`。
→ 这是 GBox 为了让**银行/支付类应用**不检测容器而做的对抗；OpenGBox 明令不实现（见 10 §3）。

---

### 10. 证据索引

| 结论 | 证据位置 |
|---|---|
| 门面与转发 | `.analysis/jadx/sources/com/vlite/sdk/a.java`、`c.java`、`g.java` |
| native 加载与 API | `com/vlite/sdk/jni/Native.java`（静态块 + 40 个 native 方法）、`NativeCallback.java` |
| Stub 家族 | `com/vlite/sdk/proxy/ComponentProxyStubs.java`、`i.java`、`StubService.java`；Manifest（见附录 A CSV） |
| Hook 框架 | `com/vlite/sdk/servicehook/a.java`、`h.java` |
| Hook 覆盖 | `client/hook/service/am/c.java`(303KB)、`pm/a.java`(168KB)、`app/InstrumentationLiteApp.java` |
| 兼容层 | `com/vlite/sdk/compat/LiteCompatibility.java`、`compat/c.java` |
| native 符号 | `libvlitecore64.so` 导出表（`bytehook_*`、`bh_*`、`bytesig_*`、`JNI_OnLoad`） |

---


# 第四部分 GMS · 账号 · 认证链路

> 本文回答一个问题：**在没有 Google 服务的手机上，容器内的应用为什么能“看见”GMS、为什么能登录 Google 账号、Play 商店为什么会工作。**
> 结论：靠四层伪造 + 一套自建账号服务。
> 关键新证据：本篇把 `com.vlite.sdk.gms.a` 的加密常量表**完整解出来了**（见 §2.2）。

---

### 1. 三件套在容器里的“身份”

| 包名 | 实体 | 作用 |
|---|---|---|
| `com.google.android.gms` | microG 改造版（`25.09.52…-gbox-0920`，vc `250952077`） | 提供 GMS 的 Binder 服务 + Google 账号 authenticator |
| `com.android.vending.mgc` | microG Companion 改造版（`40.2.48-gbox-0708`，vc `84024869`） | microG 的设置/自检 UI，独立包名避免与 Play 冲突 |
| `com.android.vending` | 真 Play 商店（`40.0.13`，vc `84001300`） | 浏览/购买/评价/自动更新 |
| `com.gbox.android.helper` | GBox 伴生壳 | 账号选择器、文件选择、内置浏览器 |

安装顺序与完整性策略见 06 §4：先 GMS，再 helper / Play；装 GMS 后会清 `com.google.android.gms.appid.xml` 与 `appid-no-backup`（防止 device id 串号）。

---

### 2. `com.vlite.sdk.gms`：GMS 专用桥

整个包只有 13 个类，分两部分：

```
gms/
├── a.java            常量与白/黑名单（字符串加密）
└── proxy/
    ├── a.java        Binder 代理基类：getBase() / isCallerScoped()
    ├── b.java        身份改写代理（uid/pid 注入）
    ├── c..k.java     11 个专用代理（各自持有加密的接口描述符 + transaction 常量）
```

#### 2.1 身份改写（最核心的一招）

```java
// gms/proxy/b.java
public boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
    long saved = Binder.clearCallingIdentity();
    try {
        Binder.restoreCallingIdentity(getIdentity(Process.myUid(), Process.myPid())); // uid<<32 | pid
        return this.a.transact(code, data, reply, flags);      // 转到真正的 GMS binder
    } finally {
        Binder.restoreCallingIdentity(saved);
    }
}
public static long getIdentity(int uid, int pid) { return ((long) uid) << 32 | pid; }
```

**为什么必须这么做**：容器内应用调 GMS 的 Binder 时，GMS 侧拿到的 `Binder.getCallingUid()` 是**宿主进程的 uid**，microG 用它反查包名 → 查到 `com.gbox.android` → 判定“不是合法调用方”而拒绝。改写后，调用的“来源身份”变成容器分配的虚拟 uid/pid，microG 反查即可得到虚拟包名。

`g/java` 文档里 `getInterfaceDescriptor()` 返回的字符串也是加密的（`a(String,int,char,String,String,Object[])` 那套四元密钥解码器），说明 **11 个代理分别对应 11 个 GMS 内部 Binder 接口**，其中 `h` 的常量 `e = 47` 提示该接口有 47 个 transaction。

> 复刻要点：这一层是“GMS 能不能用”的分水岭。没有身份改写，microG 会把容器内应用当成宿主，账号/授权全挂。

#### 2.2 常量表已解密（`gms/a.java`）

`gms/a.java` 的静态块用 `m[off+i] ^ (i * n) ^ key` 生成常量（`n = 859565151797114390`，`m` 是 1078 字符的表）。
我按“结果必须是包名/权限名”的约束把整张表还原了，得到 **34 条唯一字符串**：

**A. Google 生态包（“哪些包算 Google 家族”）**

```
com.google.android.gms            com.android.vending
com.google.android.gsf            com.android.vending.mgc
com.google.android.gsf.login      com.google.android.play.games
com.google.android.backup         com.google.android.backuptransport
com.google.android.feedback       com.google.android.partnersetup
com.google.android.setupwizard    com.google.android.onetimeinitializer
com.google.android.configupdater  com.google.android.syncadapters.calendar
com.google.android.syncadapters.contacts
com.google.android.apps.tachyon   com.google.android.apps.translate
com.google.android.wearable.app   com.google.android.wearable.app.cn
com.google.ar.core
```

**B. 敏感权限（决定“容器内授予 / 拒绝”）**

```
android.permission.READ_SMS              android.permission.SEND_SMS
android.permission.RECEIVE_SMS           android.permission.RECEIVE_MMS
android.permission.RECEIVE_WAP_PUSH      android.permission.READ_CELL_BROADCASTS
android.permission.READ_CALL_LOG         android.permission.WRITE_CALL_LOG
android.permission.PROCESS_OUTGOING_CALLS
android.permission.GET_ACCOUNTS
android.permission.DELETE_PACKAGES
android.permission.READ_RUNTIME_PROFILES
android.permission.MANAGE_EXTERNAL_STORAGE
android.permission.OBSERVE_GRANT_REVOKE_PERMISSIONS
```

交叉验证（宿主 Manifest）：`READ_SMS / SEND_SMS / RECEIVE_SMS / RECEIVE_MMS / READ_CALL_LOG / PROCESS_OUTGOING_CALLS / GET_ACCOUNTS / DELETE_PACKAGES` 等**确实声明在宿主**；而 `WRITE_CALL_LOG / MANAGE_EXTERNAL_STORAGE / OBSERVE_GRANT_REVOKE_PERMISSIONS` **没有声明** → 说明这张表同时用于“**能授予的**”和“**必须拒绝的**”两类权限判定。

这解释了 GBox 权限模型的关键设计：**权限不是容器自己说了算，而是宿主先声明 + 容器再按表伪造授予结果**（宿主没声明的，容器必须报“拒绝”，否则应用一用就崩）。

#### 2.3 五个集合的精确语义（已定位到判定点）

对静态块做 smali 级求值后可确定每个集合的成员与用途（`l`=3、`c`=6、`d`=12、`j`=6、`k`=14）：

| 集合 | 成员 | 用途与判定点 |
|---|---|---|
| `l`（3） | `{com.android.vending, com.google.android.gms, com.google.android.gsf}` | “**是不是 GMS 三件套**”；`d(String)` = `l.contains(...)` |
| `c`（6） | `{com.android.vending, com.google.android.play.games, com.google.android.wearable.app, com.google.android.wearable.app.cn, com.google.ar.core, com.google.android.apps.tachyon}` | “**会反查 GMS 的 Google 客户端**”（这些包需要看到 GMS 存在/可用） |
| `d`（12） | `{gms, gsf, gsf.login, backuptransport, backup, configupdater, syncadapters.contacts, feedback, onetimeinitializer, partnersetup, setupwizard, syncadapters.calendar}` | “**microG 用来冒充的全家桶**”（都是 GMS 生态内的系统包） |
| `j`（6） | `SEND_SMS / READ_SMS / RECEIVE_SMS / RECEIVE_MMS / RECEIVE_WAP_PUSH / WRITE_CALL_LOG` | “**短信族权限**”：命中则**转问真机**（`this.h.checkPermission()`），即真的去要系统权限 |
| `k`（14） | `DELETE_PACKAGES / READ_RUNTIME_PROFILES / OBSERVE_GRANT_REVOKE_PERMISSIONS / GET_ACCOUNTS / READ_CELL_BROADCASTS / READ_CALL_LOG / WRITE_CALL_LOG / PROCESS_OUTGOING_CALLS / MANAGE_EXTERNAL_STORAGE` + 5 个短信族 | “**危险权限**”：命中则**直接 return 0（伪造已授予）**，除非该包在 `this.k` 有显式拒绝记录 |

`f()` = `c ∪ d`，即“按 GMS 生态对待”的总白名单（jadx 反编译失败，smali 里是 `c.contains || d.contains`），全树 21 个调用点。

**唯一权限分流点**：`server/virtualservice/permission/b.java:186-245` 的 `checkPermission`——

```java
if (j.contains(perm))  return this.h.checkPermission(perm, pkg, userId);   // 短信族：问真机
if (k.contains(perm))  return this.k.hasDenied(pkg, perm) ? -1 : 0;         // 危险权限：伪造授予
if (ACCOUNT_MANAGER.equals(perm) || RECEIVE_BOOT_COMPLETED.equals(perm)) return 0;  // 无条件放行
if (perm.startsWith("android.permission.INTERACT_ACROSS_USERS")) return -1;
// 例外：com.facebook.katana 不给伪造危险权限（否则 FB 直接崩）
```

这就是“容器内 App 申请权限为什么不弹系统框”的全部答案：**容器自己实现了一个 IPermissionChecker**，按上面的表决定“真问 / 假授 / 拒绝”。

---

### 3. 账号链路

#### 3.1 三条路径

```
① 容器内应用 → AccountManager.getAuthToken(com.google)
      → vlite 虚拟 AccountManager 服务（server/virtualservice/accounts/*）
      → 宿主 com.gbox.android.components.h（extends vlite accounts 的 IAccountManager 代理，62 个方法）
      → 真实 IAccountManager（宿主进程视角）
      → microG 的 authenticator（com.google.android.gms 内的 AuthService）
      → HTTPS → accounts.google.com

② 容器内 Play 商店的“添加账号”UI
      → com.vlite.sdk.proxy.ChooseTypeAndAccountActivity / ChooseAccountTypeActivity / GPAddAccountActivity
      → 宿主 CustomAuthenticationService（AbstractAccountAuthenticator）
      → 同上

③ 容器内应用需要“选哪个账号 / 选哪个文件 / 开网页”
      → com.gbox.android.helper 的 CredentialSelectorActivity（Android Slices 渲染凭据项）
      / IntentActivity（GET_CONTENT）/ BrowserActivity（http/https）
```

#### 3.2 关键类

| 类 | 角色 |
|---|---|
| `com.vlite.sdk.server.virtualservice.accounts.m` | **虚拟 `IAccountManager`** 的实现（`addAccount` / `getAuthToken` / `invalidateAuthToken`…），内含 **12 小时 token 缓存**（`43200000` ms） |
| `com.vlite.sdk.server.virtualservice.accounts.h.b` / `...accounts.b` | 虚拟账号服务基类/接口 |
| `com.gbox.android.components.h` | 宿主实现：**62 个 public 方法**，每个都转发给真实 `IAccountManager T`，把回调包成内部类 `h.b`（`IAccountManagerResponse.Stub`） |
| `com.gbox.android.components.CustomAuthenticationService` | 宿主 `Service`，托管 `AbstractAccountAuthenticator`，实现 `addAccount/getAuthToken/updateCredentials/confirmCredentials/getAuthTokenLabel/hasFeatures/features` |
| `com.gbox.android.components.WhatsAppAuthenticationService` | 同上，给 WhatsApp 专门适配（`com.whatsapp` 账号类型） |
| `com.vlite.sdk.proxy.GPAddAccountActivity` | 容器自实现的“添加账号”页：**硬编码 accountType `"com.google"`**，直接调 `accounts.m.getDefault().addAccount(...)` |
| `com.vlite.sdk.proxy.ChooseTypeAndAccountActivity` / `ChooseAccountTypeActivity` | 账号类型/账号选择页（替代系统与 GMS 界面） |
| `com.vlite.sdk.gms.proxy.*` | 账号相关的 Binder 身份改写（见 §2.1） |
| `helper/…/credentials/CredentialSelectorActivity` + `SliceData` | 容器内的凭据选择 UI（Android Slices 渲染） |

#### 3.3 token 类型与用途

| 常量 | 值 | 用途 |
|---|---|---|
| `GOOGLE_ACCOUNT_TYPE` | `com.google` | 账号类型 |
| `GOOGLE_PLAY_AUTH_TOKEN_TYPE` | `oauth2:https://www.googleapis.com/auth/googleplay` | **下载管线取 token**（见 05 §2.2） |
| `GOOGLE_PLAY_CERT` | 常量 | Play 证书指纹（用于合法性判断） |

---

### 4. 签名与版本伪装

#### 4.1 版本号：不是运行期伪造，而是“内置 APK 自己的 versionCode”

`250952077`（GMS）与 `84024869`（MGC）**写在 `assets/preset_app_versions.json`**，随 APK 安装进容器；在 `com.gbox` 的 Java 代码里搜这两个数字 **0 命中**。
即：microG 是**重新构建**时装上了假 `versionCode/versionName`（`-gbox-0920` / `-gbox-0708` 是改造者标记），不是运行期 hook 改的。

这解释了为什么 microG fork 的 Java 代码里找不到任何 "gbox" 字样——**改造发生在构建参数层，而不是代码层**。

#### 4.2 签名：两套机制并存，但都不是“全局伪造”

**（1）microG 侧：上游自带的 fake-signature 机制。**
microG 有 `FAKE_PACKAGE_SIGNATURE` 权限 + `fake-signature`/`other-signature` 元数据 + `AAAA*`(377 条)/`NAVI*`(108 条) 指纹库 + 华为 `com.huawei.signature.diff` 三件套，证书值是 AOSP 测试 key（`CN=Android,O=Google Inc.`）。这套是**上游行为**，与 GBox 无关（详见 07 §5）。

**（2）宿主侧：按调用栈定向替换。**（`components/a0.java:1736-1755`）

```java
// 只有当调用栈里出现华为地图 SDK 的 MapClientIdentify.cregisterIdentity / registerIdentity 时，
// 才把 PackageInfo.signatures 替换成 utils/p.GOOGLE_PLAY_CERT（Google 官方证书，硬编码于 p.java:24）
if (stackContains("com.huawei.hms.maps.MapClientIdentify.cregisterIdentity")) {
    packageInfo.signatures = GOOGLE_PLAY_CERT;
}
```

含义：
1. **Play 商店并不真的校验 GMS 签名**（否则 GBox 必须全局伪造）；
2. 只有个别第三方 SDK（这里是华为地图）会做“GMS 是否官方签名”的比对，才需要点名兜底；
3. 全局伪造签名会带来兼容性/风控风险，GBox 选择不做。

> 对复刻的启示：**签名伪造应做成“按包 + 按调用方”的白名单策略**，默认关闭，遇到具体 SDK 再开——这比“全局返回 Google 证书”稳得多。

#### 4.3 GMS 三件套被伪装成“系统应用”

`server/virtualservice/pm/y.java:1268-1291`：

```java
if (gms.a.d(pkg)) {                    // 命中 l（三件套）
    flags = (flags & ~FLAG_SYSTEM) | FLAG_SYSTEM;   // 强制置 FLAG_SYSTEM
}
```

很多第三方 SDK 用 `(applicationInfo.flags & FLAG_SYSTEM) != 0` 判断“GMS 是不是系统级”，这一行把答案变成“是”。

#### 4.4 宿主真机环境的判断

`GBoxMarketEnvChecker`（44 KB）用两个哈希常量判断宿主是否真的装了 GMS / Play：

```java
GMS_PACKAGE_HASH = "E5182720425068E41BAA77AAA36485E3B044813F5F1B9B2F0CAEA14BF75AAA12";
GP_PACKAGE_HASH  = "6BC560052007DFB4486F378DB708538F170F77123C84987201F47CC30D994169";
```

配合 `installToHost`（把 GMS 装到宿主而非容器）、鸿蒙签名白名单（`hwDiffSignature.xml`）、`hw_sc.anco.enable` 属性判断，决定“用宿主的 GMS”还是“用容器内的 microG”。

#### 4.5 包可见性分流

`context/e.java:76` 的 `f(pkg)` 是“容器内某个包要不要被注入/冒充”的总闸：

```
GMS 生态（c∪d）        → 不注入（由 microG 冒充）
com.google.* / Chrome  → 不注入
com.android.*          → 注入
其余                    → 注入
```

即：**容器内所有 `com.google.*` 一律交给 microG，绝不让真包出现**，这是避免“两个 GMS 打架”的关键。

---

### 5. 宿主与 microG 的私有握手

`CheckEnvProvider`（authority `com.gbox.android.check_env`，权限 `com.gbox.android.mg.checkenv`）是 microG 与宿主的**唯一官方通道**，三重门槛：

```java
// provider/CheckEnvProvider.java
1) extras.getString("who").equals("com.google.android.gms")   // 只服务 microG
2) authority.equals(getContext().getPackageName() + ".check_env")
3) method ∈ { check_env, mg_event, check_mk }
   - check_env  → 返回 platform / channel / package_name
   - mg_event   → 转发埋点（含 get_token_time → compact.k.d()）
   - check_mk   → 专用 HandlerThread("mg-method-handler") 排队执行
```

含义：**GBox 让 microG 能反过来问“我在谁家里跑、什么渠道、什么包名”**，用于 microG 侧的行为分支（例如是否显示 GBox 专属提示、是否上报 token 获取耗时）。

`HostApiServiceProvider`（`com.gbox.android.host_api`）则是 helper 插件的主通道：`Provider.call("connect_host_action", bundle)`，用 `host_binder_key` / `plugin_binder_key` 互换 Binder（见 06 §3.6）。

---

### 6. 复刻映射（OpenGBox）

| GBox 机制 | 我们的做法 |
|---|---|
| microG 打补丁改版本号 | **不改 microG**：`core-gmscompat` 的 FakePM 应答表报版本（可配置），microG 保持官方包可升级 |
| 容器 PM 返回 Google 证书 | 同上：只返回**证书 DER 字节**供比对 |
| Binder 身份改写（`gms/proxy/*`） | 必须自研：`Binder.clearCallingIdentity()` + 虚拟 uid/pid（API 见 08 §4.2） |
| 宿主自建 IAccountManager 服务（62 方法） | 必须：先做 `getAuthToken / getAccountsByType / addAccount / invalidate` 四个最小集，再补 session 类 |
| 容器自实现账号 UI（3 个 Activity） | 简化：直接复用 microG 的登录界面（`org.microg.gms.ui`），只保留“账号选择”一个界面 |
| 敏感权限表 | 直接沿用这张表（包名 + 权限），但**以配置形式**存在，便于随系统版本调整 |
| CheckEnvProvider 握手 | 可选：我们不需要 microG 反向查询，除非要做“GBox 式诊断” |

---

### 7. 未解之谜

1. 11 个 `gms/proxy/*` 分别对应哪些 GMS Binder 接口（描述符加密，需动态 hook `getInterfaceDescriptor()` 打印）。
2. `components/h.java` 62 个方法中，哪些是“直通”、哪些做了改写（如 `getAuthToken` 的 options 是否注入 `callerUid`），未逐方法确认。
3. `GBoxMarketEnvChecker.GMS_PACKAGE_HASH` / `GP_PACKAGE_HASH` 具体是什么哈希（证书？APK？）未验证。
4. Play 商店对 GMS 签名的具体校验点（是否真的比对证书）未在 Play 侧确认，只能从“必须伪装”反推。

---

### 8. 证据索引

| 结论 | 证据 |
|---|---|
| 身份改写 | `com/vlite/sdk/gms/proxy/b.java`（`onTransact` + `getIdentity`） |
| 常量表 | `com/vlite/sdk/gms/a.java`（`b()` 密文表 + `a(char,int,int,Object[])` 解码）；解码脚本 `.analysis/scripts/decode_gms_consts.py` |
| 虚拟账号服务 | `com/vlite/sdk/server/virtualservice/accounts/**`；`com/gbox/android/components/h.java`（62 方法） |
| 账号 UI | `com/vlite/sdk/proxy/GPAddAccountActivity.java`、`ChooseTypeAndAccountActivity.java`、`ChooseAccountTypeActivity.java` |
| Authenticator | `com/gbox/android/components/CustomAuthenticationService.java`、`WhatsAppAuthenticationService.java` |
| 环境握手 | `com/gbox/android/provider/CheckEnvProvider.java`、`HostApiServiceProvider.java` |
| 版本/签名 | `assets/preset_app_versions.json`；`aapt dump badging`；`utils/GBoxMarketEnvChecker.java` |
| token 类型 | `com/gbox/android/utils/p.java:20` |
| helper 凭据 | `.analysis/jadx-helper/sources/com/gbox/android/helper/credentials/**` |

---


# 第五部分 商店与下载管线

> 结论先行：GBox **没有自己实现 Play 协议**——它直接把 **Aurora Store 的 `gplayapi`（657 个类）** 打进包里，用它拿下载直链；自己实现的是“**下载编排 + 本地数据库 + 安装到容器 + 与 Play 商店状态联动**”这一层。
> 这对我们是好消息：开源仿制可以直接用同一个库（GPL-3，隔离成独立模块）。

---

### 1. 三条下载源（统一接口）

`com.gbox.android.download.e0` 是下载源接口，三个实现：

| 实现 | `sourceType` | 用途 | 证据 |
|---|---|---|---|
| `n0.java` | `"gp"` | Google Play 下载（Aurora gplayapi） | `n0.java:9` `TAG="GpDownloadSource"`、`:20` `sourceType="gp"` |
| `t0.java` | `"microg"` | microG 系组件（GMS / MGC / helper）的下载与更新 | `t0.java:9` `TAG="MicroGDownloadSource"` |
| `z0.java` | `"mlkit"` | ML Kit 资源包（`DownloadCenterActivity` 里 `enqueueMlKitDownload`） | `z0.java` `sourceType="mlkit"` |

未注册的源会抛：`No DownloadSourceHandler registered for sourceType=…`（`f0.java`）。

接口职责（从 `DownloadSourceRequest` 的字段可反推）：

```kotlin
interface DownloadSourceHandler {           // 语义还原，非原签名
    val id: String                          // sourceType
    fun requestDownload(req: DownloadSourceRequest)   // 发起
    fun resolveUrls(req): DownloadResolveResult       // 解析直链
    fun validate(group: DownloadGroup): Boolean       // 复用/去重校验
    fun isProtected(group): Boolean                   // 是否受保护（不可被清理）
    fun extraJson(group): String                      // 断点/续传所需的附加状态
    fun onFailure(failure: UrlFailure): Boolean       // 失败分类处理
}
```

`DownloadSourceRequest` 字段（原文 toString 可直接看到）：
`sourceType, packageName, versionCode, offerType, appName, iconUrl, appSize, installHost, resolvedInstallHost, dependencyPackages, skipGmsIfInstalled, skipGpIfInstalled, urls, fileName, mimeType, sourceExtras, initiator, requestSource`。

> 注意 `skipGmsIfInstalled` / `skipGpIfInstalled` / `installHost`：GBox 支持“**装到容器**”与“**装到宿主**”两种目标，且“宿主已有 GMS 就跳过安装”的分支。

---

### 2. gp 源：Aurora gplayapi 的实际用法

#### 2.1 端点与请求（全部在 `com/aurora/gplayapi/d.java`）

基址 `https://android.clients.google.com`：

| 用途 | 路径 |
|---|---|
| 获取下载清单 | `/fdfe/acquire`（POST protobuf） |
| 取直链 | `/fdfe/delivery`（GET 查询串） |
| 取 deliveryToken | `/fdfe/purchase`（POST） |
| 认证 | `/auth`（表单） |
| 设备注册 | `/checkin`（protobuf） |
| 设备配置 | `/uploadDeviceConfig` |
| 目录 | `/fdfe/toc` |
| 条款 | `/fdfe/acceptTos` |

关键请求参数：

- **UA 硬编码**：`Android-Finsky/29.2.15-21 [0] [PR] 426536134 (api=3,versionCode=82921510,sdk=25)`（`d.java:26`）；另一处 `DeviceInfoProvider:384` 用 `Vending.version/versionString` 动态拼。
- **acquire**：`AcquireRequest{package.payload{setF2(1).setF3(3)}, packageName, versionCode, offerType, nonce, F25=2}`（`helpers/PurchaseHelper.java:89`）；**返回值被 try/catch 吞掉，成败由 delivery 决定**。
- **delivery**：`GET /fdfe/delivery?ot=&doc=<pkg>&vc=<vc>[&bvc][&pf][&mn][&ch][&dtok=<deliveryToken>]`。
- **deliveryToken**：`POST /fdfe/purchase`，取 `payload.buyResponse.encodedDeliveryToken`；非 2xx 返回空串。
- **X-DFE 头**（`providers/b.java:31-64`）：`Authorization: Bearer`、`X-DFE-Device-Id`（gsfId）、`X-DFE-Client-Id: am-android-google`、`X-DFE-Network-Type: 4`、`X-DFE-Request-Params: timeoutMs=4000`、`X-DFE-Encoded-Targets`、`X-DFE-Phenotype`（两段固定 base64），可选 `X-DFE-Cookie`/`Device-Config-Token`/`Device-Checkin-Consistency-Token`/`MCCMNC`。
- **/auth 表单**（`providers/c.java`）：`client_sig=38918a453d07199354f8b19af05ec6562ced5788`、`callerPkg/app=<GMS 包名>`、`token_request_options=CAA4AVAB`、`check_email=1`、`system_partition=1`。
- **`ch` 参数**（证书哈希）：对**容器内已装应用**取 `Signature → X509 → SHA-1 → Base64(NO_WRAP)`（`utils/p.java:204-226`）；包信息优先走容器 SDK，回落宿主 PM —— 这就是为什么它能对容器内应用算出 Play 认可的 `ch`。

#### 2.2 返回与文件命名

`PurchaseHelper` 把 `AndroidAppDeliveryData` 装配成 `PlayFile`：

| 返回字段 | 落地文件名 |
|---|---|
| `downloadUrl / sha1 / sha256` | 固定 `base.apk` |
| `additionalFile` | `main.<vc>.<pkg>.obb`（`fileType==0`）或 `patch.<vc>.<pkg>.obb` |
| `splitDeliveryData` | `<split_name>.apk` |
| 全空 | 抛 `EmptyDownloads` |

状态码映射（`PurchaseHelper:222-240`）：`1` 成功；`2/9` AppNotSupported；`3` AppNotPurchased（“app not purchased or current account has no entitlement”）；`7` AppRemoved；其他 → Unknown。

> `gzippedDownloadUrl` 字段存在但代码未使用；**没有 `Range` 头**（`com/gbox/**` 0 命中），断点续传靠 `RandomAccessFile` + Room 状态记录实现。

#### 2.3 token 三级链（GBox 的实现路径）

```
master token（宿主账号）
   → /auth?service=ac2dm            （providers/c.a）
   → AAS "Token"                     （providers/c.b）
   → Play "Auth"                     （service = oauth2:https://www.googleapis.com/auth/googleplay）
失败文案：Could not generate AAS Token / …OAuth Token
```

- GBox **不调用 `GoogleAuthUtil`**（0 命中），而是走 vlite 的虚拟账号服务 `server/virtualservice/accounts/{a,h}` 的 `getAuthToken`。
- `AuthData` 缓存与重试在 `manager/f.java`：`AUTH_BUILD_MAX_ATTEMPTS = 2`、静态 `authData/lastAuthToken/lastAuthAccount`、`authBuildLock`、键 `auth_probe_account`/`auth_probe_valid`，结果类型 `Success(authData)` / `Failure(reason, error)`。

#### 2.4 关键代码（`n0.java`）

```java
public DownloadResolveResult B(AuthData authData, DownloadSourceRequest request) {
    String pkg = request.getPackageName();
    long vc = request.getVersionCode();
    int offerType = request.getOfferType();

    PurchaseFilesResult r = z(authData, pkg, vc, offerType);        // 主包
    if (!r.i()) return DownloadResolveResult.fail(...);
    List<PlayFile> files = r.h();

    List<DependencyPackage> deps = x(request.w());                  // splits / 依赖包
    PurchaseFilesResult rd = y(authData, deps);                     // 依赖包直链
    List<PlayFile> all = plus(files, rd.h());

    boolean hasObb = anyMatch(all, f -> f.getType() == PlayFile.Type.OBB);
    ExtraData extra = new ExtraData(pkg, vc, …, deps, …, hasObb, …);
    DownloadGroup group = new DownloadGroup(pkg + "_" + vc, sum(size), all.size(), json(extra), l());
    group.Y(new AppInstallPendingTask(group.getId()));              // 挂"待安装"任务
    return new DownloadResolveResult(group, items(all), null, hasObb, 0, …);
}

// 真正取直链：
new com.aurora.gplayapi.helpers.PurchaseHelper(authData)
        .purchase(packageName, versionCode, offerType)          // → AndroidAppDeliveryData
```

**这就是 Aurora 的标准流程**：`PurchaseHelper.purchase()` → `AndroidAppDeliveryData` → `downloadUrl / gzippedDownloadUrl / additionalFile(OBB) / splitDeliveryData`。所以仓库根目录才会出现 `GooglePlay.proto`、`AcquireApp.proto`（gplayapi 的 protobuf 定义被打包进 APK 根）。

#### 2.5 AuthData（票据）从哪来

```java
com.gbox.android.manager.f.a.Success s = manager.auth();     // 认证管理器返回 Success/Failure
AuthData authData = s.d();                                   // → Aurora AuthData（email + token）
```

- token 类型常量：`GOOGLE_PLAY_AUTH_TOKEN_TYPE = "oauth2:https://www.googleapis.com/auth/googleplay"`（`utils/p.java:20`）。
- 账号类型：`GOOGLE_ACCOUNT_TYPE = "com.google"`；证书常量：`GOOGLE_PLAY_CERT`（同文件）。
- 取 token 的路径与“容器内账号服务”一致：宿主 `CustomAuthenticationService` / `components/h.java` → microG 的 authenticator（详见 04）。

#### 2.6 与 Play 商店界面的联动（关键但容易漏）

容器对 Play 商店注入了 `AppCallbackImpl`（应用生命周期回调），其中：

```java
// AppCallbackImpl.java:424
Request req = new Request.Builder().url("https://play-fe.googleapis.com/fdfe/toc").get().build();
```

以及大量对 `com.google.android.finsky.*` 视图类名的判定（`ScreenHostFrameLayout`、`ButtonView`、`UnauthenticatedMainActivity` 等）。

含义：**GBox 在“观察”Play 商店的界面状态**（是否登录、是否在加载、是否在详情页），用于：
1. 判断“Play 是否可用/已登录”，决定自己的下载管线是否接管；
2. 在 Play 卡住时给出 `GpErrorDialogActivity` / `UnableStartGmsGooglePlayDetailsActivity` 兜底；
3. `HostIntentInterceptor` 处理 `com.android.finsky.APP_DETAILS_DIALOG` 这类 Play 内部 Intent。

> 复刻建议：**不要**去 hook Play 的 UI。用 Aurora 客户端自建浏览页，Play 商店仅作为“用户可选装”的独立应用。

---

### 3. 下载编排层

| 组件 | 文件（体积） | 职责 |
|---|---|---|
| `DownloadOrchestrator` | `v.java`（411 KB，最大单文件） | 队列编排：resolve → 去重/复用（`reuse validation`）→ 入队 → 完成校验 → 清理（`protected group` 不删） |
| `DownloadService` | `DownloadService.java`（130 KB，41 个方法） | 前台服务：start/pause/cancel/priority/`dedicatedLane`（专用通道）、中断恢复（`interruptedRunningIds`） |
| `DownloadContentProvider` | 57 KB | 对外（宿主 UI / 容器内）查询下载状态 |
| `DownloadDatabase`（Room） | `db/*`（`DownloadDatabase_Impl` 等 8 个类） | 持久化 `DownloadGroup` / `DownloadItem` / `ExtraData` / 错误负载 |
| 模型 | `model/DownloadGroup`(26 KB)、`DownloadItem`(23 KB)、`ExtraData`(30 KB)、`DownloadErrorPayload`(14 KB)、`DependencyPackage` | 见 §4 |
| 前置校验 | `appsupdate/o.java`（`DownloadPrecheck`）、`appsupdate/s.java`（`InstallPermissionGate`） | 空间/网络/权限 |
| 待安装 | `appsupdate/AppInstallPendingTask.java` | 下载完成后自动安装（挂到 group 上） |

设计要点（值得抄）：

1. **Group 概念**：一次“应用版本”下载 = 1 个 group，含 N 个 item（base + splits + OBB）；`group.id = "<pkg>_<versionCode>"`。
2. **状态机 + 复用**：同一 `(pkg, vc, source)` 的 group 若已完成，直接复用，不重复下载；`reuse validation` 失败则重建。
3. **保护标记**：正在使用/待安装的 group 不可被“清理缓存”删掉。
4. **通道隔离**：`dedicatedLane` 让大文件（OBB）不与小文件争带宽。
5. **中断恢复**：进程被杀后按 `interruptedRunningIds` 恢复。
6. **失败分类**：`UrlFailure` + `failReason` 码表（`n0.u(reason)` 映射），分别对应“网络/版权地区限制/需要购买/无直链”等。

---

### 4. 数据模型（可直接复用为我们的 schema）

```kotlin
data class DownloadGroup(
    val id: String,              // "<pkg>_<vc>"
    val displayName: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val itemCount: Int,
    val status: Int,
    val extraJson: String,       // ExtraData 序列化
    val sourceType: String,      // gp / microg / mlkit
    val pendingTask: AppInstallPendingTask?
)

data class ExtraData(
    val packageName: String, val versionCode: Long,
    val appName: String?, val iconUrl: String?, val offerType: Int,
    val appSize: Long?, val installHost: Int,
    val dependencyPackages: List<DependencyPackage>,
    val hasObb: Boolean,
    val skipGmsIfInstalled: Boolean, val skipGpIfInstalled: Boolean,
    /* …共 20+ 字段，含 947908 这种默认掩码构造 */
)

data class DependencyPackage(
    val packageName: String, val versionCode: Long, val offerType: Int, val splitName: String?
)
```

---

### 5. 安装落地

```
下载完成 → AppInstallPendingTask
   → 容器安装（SDK().y(apkPath, InstallConfig)）
      · 宿主侧安装入口在 vlite 的 pm/o.java(35 处)、pm/y.java(18)、pm/installer/f.java(6)
   → OBB 放到容器对应目录（虚拟 /sdcard/Android/obb/<pkg>/）
      · ObbAuthCoordinator 状态：READY / NEED_RESTART / NEED_PERMISSION
      · BaseMainApplication:361 挂载 ObbAuthCoordinator
   → 通知 Play 商店/宿主刷新（可选）
```

补充事实：

- **没有 install referrer**（全库 0 命中）。
- “已安装”状态同步：容器内 Play 商店直接读 `PackageManager`；`FDFE contentSync / library / modifyLibrary` 常量存在，但**未找到调用点**（即 GBox 未主动调用 modifyLibrary 同步）。
- OBB 命名：`main|patch.<vc>.<pkg>.obb`；`ObbAuthProxyActivity` 参数 `obb_auth_type`，负责等待/取消并收尾。

---

### 6. 复刻方案（OpenGBox)

#### 6.1 选型

| 需求 | 方案 |
|---|---|
| 搜索/详情/下载直链 | fork **Aurora `gplayapi`**（GPL-3）→ 独立模块 `store-client`（独立 APK/独立进程，AIDL 交互） |
| 登录 | 用容器内 microG 的 Google 账号（`oauth2:…googleplay` token），或 Aurora 的匿名登录 |
| 编排/DB/服务 | 自研（Apache-2.0），照抄上面的 Group/item/状态机语义 |
| 安装 | 容器 API（我们自己的 `Container.install`） |
| Play 商店 | 不内置；用户可自装，我们不 hook 其 UI |

#### 6.2 最小实现（伪代码）

```kotlin
class GpSource(private val api: PlayApi, private val auth: AuthProvider) : DownloadSource {
    override val id = "gp"

    override suspend fun resolve(req: DownloadSourceRequest): Resolved {
        val authData = auth.authData(req.accountKey)          // 来自 microG AccountManager
        val files = api.purchase(authData, req.pkg, req.vc, req.offerType)  // base + splits + obb
        val obb = files.filter { it.type == PlayFile.Type.OBB }
        return Resolved(groupId = "${req.pkg}_${req.vc}", items = files.map { it.toItem() }, hasObb = obb.isNotEmpty())
    }
}

class Orchestrator(db: DownloadDao, service: DownloadServiceConn) {
    suspend fun enqueue(req: DownloadSourceRequest): GroupId {
        db.findCompleted(req)?.let { if (source.validate(it)) return it.id }   // 复用
        val resolved = sources[req.sourceType]!!.resolve(req)
        val id = db.insertGroup(resolved)
        service.start(id, lane = if (resolved.hasObb) Lane.BULK else Lane.DEFAULT)
        return id
    }
}
```

#### 6.3 与 GBox 的差异

| 维度 | GBox | OpenGBox |
|---|---|---|
| 协议实现 | 内嵌 Aurora gplayapi（GPL 代码进闭源包） | 独立 GPL 模块，进程/仓库隔离 |
| 界面 | 依赖真 Play 商店 + 回调注入 | 自建浏览页（Aurora 风格），Play 可选 |
| 下载源 | gp / microg / mlkit | gp / microg（mlkit 不做） |
| 失败兜底 | Play 错误弹窗 | 结构化错误码 + 引导文案 |

---

### 7. 未解之谜

1. `DownloadOrchestrator`（411 KB）里 `dedicatedLane` 的具体分配策略、并发上限、重试退避参数未逐行确认。
2. `PurchaseHelper.purchase()` 传入的 `offerType` 取值来源（1=付费/2=免费？）与 `libraryId` 是否设置未确认。
3. 下载完成的“校验”（是否校验 `AndroidAppDeliveryData` 里的 `sha1/size`）未定位到具体代码；`hasObb` 之后的 OBB 落盘路径未逐行确认。
4. Play 状态联动（`/fdfe/toc`）失败时的行为分支未完全还原。

---

### 8. 证据索引

| 结论 | 证据 |
|---|---|
| 三条下载源 | `download/n0.java`(gp)、`t0.java`(microg)、`z0.java`(mlkit)、`f0.java`(未注册异常) |
| Aurora gplayapi | `com/aurora/gplayapi/**`（657 文件）、`n0.java:656` `new PurchaseHelper(authData).purchase(...)` |
| AuthData 来源 | `n0.java:151` `manager.f.a.Success.d()`；`utils/p.java:20` token type |
| 编排/服务/DB | `download/v.java`、`DownloadService.java`、`download/db/*`、`DownloadContentProvider.java` |
| 模型 | `download/model/*`、`DownloadSourceRequest.toString()` |
| Play 联动 | `AppCallbackImpl.java:424`（`/fdfe/toc`）、`HostIntentInterceptor.java:172`（`APP_DETAILS_DIALOG`） |
| OBB | `download/ObbAuthProxyActivity.java`（`obb_auth_type`） |
| 安装 | `appsupdate/AppInstallPendingTask.java`、`download/n0.java:121` |

---


# 第六部分 宿主业务与运营模块

> 结论先行：GBox 的“业务层”本质是一套**围绕容器 SDK 的产品化外壳**——它不实现虚拟化，只负责“首启准备、预置安装与体检、应用列表/启动/安装、更新、权限向导、帮助中心”，外加商业化与运营。真正难的部分在 03/04/07，本篇讲**产品形态与接口面**。

---

### 1. 四层结构与一条不变式

| 层 | 载体 | 职责 |
|---|---|---|
| L1 宿主 | `com.gbox.android` | 首启引导、应用列表、安装/更新、设置、帮助中心、云端配置、商业化 |
| L2 容器 | `com.vlite.sdk.*`（同 APK） | 以“多实例包名”装载第三方 APK，代理 AMS/PMS/Binder |
| L3 GMS 替身 | `com.google.android.gms` / `com.android.vending` / `com.android.vending.mgc` | 让容器内应用拿到“看起来真实”的 Google 服务 |
| L4 插件 | `com.gbox.android.helper`（独立 APK） | 账号选择器、文件选择、内置浏览器 |

**关键不变式**：容器实例使用**改名后的包名**（宿主前缀 `com.gbox.` 拼接/剥离），同一份代码可在多个“包名身份”下运行 → 多开/克隆的基础。

```java
// activities/BaseLaunchAppActivity.java:388
this.mVLitePackageName = str != null ? str.replace("com.gbox.", "") : null;
```

业务层所有“安装/卸载/是否在装/取包信息/启动组件”都走容器门面 `SDK()`（`com.vlite.sdk.i.r()`），**不走系统 PackageManager**。

---

### 2. 首启时序（真实类名版）

```
Application(MainApplication)  → Bugly / HMS / MMKV / 容器 SDK 初始化
   ▼
SplashActivity
   ├─ settingsViewModel 读取设置
   ├─ launch { RuntimeEnvironmentChecker.i(ctx) }       // 异步准备运行环境，不阻塞 UI
   ├─ launch { accountViewModel.g() }                    // 账号预取
   ├─ 未同意协议 → 弹协议（url_about_protocol / url_about_privacy）
   └─ 已同意 → C(delay) → I()：取 KEY_FORWARD，跳 MainActivity（附 origin intent）
   ▼
MainActivity（ViewPager2：NavigationFragment + HomeFragment）
   ├─ checkMicroGInstallGuider()         // microG / companion 安装引导
   ├─ scheduleNewUserGuideCheck()        // 新手引导
   └─ onNewIntent → deeplink 分发
   ▼
LaunchAppActivity（透明主题 + 进度页）
   ├─ 拉广告配置 / 插件配置
   ├─ RuntimeEnvironmentChecker.h(ctx, pkg, progressCb)   // 环境准备（含预置安装）
   │    特殊分支：youtube → compact/k.b()；com.android.vending → compact/d.d0()
   └─ 启动真正的容器实例
```

进度文案：`message_format_prepare_environment`（“准备环境 (i/n)”）。失败/权限不足有独立分支（`message_required_permission_denied`）。

---

### 3. 环境准备流水线（`PrepareEnvironmentManager`）

调用顺序（`manager/y.java` 的 `q()`）：

```
z()   AutoStartService 启动 + 容器 server 生命周期监听
g()   一次性修复 gservices.db 的 uncertified_status
t()   取 DeviceEnvInfo（设备模板）并写入 preparedDeviceConfig
v()   preparePresetApps —— 预置 APK 安装（GMS / helper / Play）
s()   容器 PackageConfiguration 注入（见下）
u()   异步收尾
D()   WhatsApp 账号同步到宿主
f()   设备环境二次刷新
```

**`s()` 是容器策略注入点**，也是复刻时必须照抄语义的地方：

```java
SDK().B(SDK().h().E()
        .y(setOf(gms.a.g, gms.a.e))                     // 允许注入的包
        .r(setOf("com.microsoft.intune.mam.policy",     // 屏蔽的 Provider
                 "com.instagram.contentprovider.FamilyAppsUserValuesProvider"))
        .q(), true);
SDK().e0(new PackageConfiguration.b()
        .r(AppCallbackImpl.class)          // 应用生命周期回调
        .w(HostIntentInterceptor.class)    // Intent 拦截
        .q(true)
        .x(AppNotificationInterceptor.class)// 通知拦截
        .s(DeviceOverrideImpl.class)       // 设备信息覆盖
        .m(), true);
```

> 这四个 listener 就是“容器内应用看起来像真机”的业务侧着力点：生命周期回调、Intent 拦截、通知拦截、设备覆盖。开源版必须提供等价扩展点（见 08 §4.2）。

---

### 4. 预置应用：安装、校验、修复

#### 4.1 安装（assets → cacheDir → 容器）

```java
File f = new File(context.getCacheDir(), assetPath);
io.b.S(f);                                        // 清目录
ktx.d.a(context.getAssets(), assetPath, f);       // assets 拷出
ResultParcel r = SDK().y(f.getAbsolutePath(),
    new InstallConfig.b().o(true).p(true)          // 静默 + 覆盖
        .n(mapOf("gxreferrer" to "com.gbox.android")).i());
```

细节（都有代码证据）：

1. 安装走**容器**，不是 `PackageInstaller`。
2. 安装来源标记 `gxreferrer=com.gbox.android`（归因用）。
3. **GMS 首次安装成功后**会清掉所有已装实例里的 `shared_prefs/com.google.android.gms.appid.xml` 与 `no_backup/...appid-no-backup` —— 防止换 GMS 后 device id 串号。
4. 若 GMS 已装但 GSF 缺失 → 先卸载 GMS 再强制重装。

#### 4.2 四层完整性校验（`PresetAppIntegrityChecker`）

| 检查 | 失败原因 |
|---|---|
| 是否属于预置集（GMS / helper / Play 三个“必须健康”） | — |
| 是否已安装 | `not_installed` |
| 版本是否落后于清单 | `outdated installed=… expected=…` |
| `sourceDir` 存在且非空 | `no_source_dir` / `apk_missing` |
| APK 结构合法（有 Manifest、有 `classes*.dex` 且首 4 字节 `dex\n`） | `apk_structure_invalid` |
| 大小一致 | `size_mismatch` |
| SHA-256 一致 | `sha256_mismatch` |

**故意的短路**：当“已安装版本 > 清单版本”时直接判健康、跳过 size/sha256 —— 即“用户自己升级过 GMS 不被回滚”。复刻必须保留，否则会与用户的手动升级打架。

#### 4.3 修复与巡检

- `repair`：强制重装 → 失败则卸载再装 → 装完复核 → 并发用 `Mutex` + `ConcurrentHashMap<pkg, Deferred>` 去重。
- `PresetAppGuard`：静默巡检（`silent_check_start/end`）→ 需要时弹修复对话框 → 修复完成后发 `invisibleRepairDone` 流，首页据此刷新。
- 轮询 `isPackageInstallationInProgress()`，带 `retry_wait_timeout`。

---

### 5. 应用管理

| 能力 | 实现要点 |
|---|---|
| 安装 | 容器 `install(apk, InstallConfig{silent, overwrite, referrer})`；宿主安装（host install）3 秒去重窗口 |
| 卸载 | 容器 `uninstall(pkg)` + 数据清理 |
| 多开/克隆 | `CloneActivity` 调 `SDK().y("package:" + 原包名, cfg)`，由**容器**生成 `com.gbox.<pkg>` 实例；宿主不复制 APK |
| 快捷方式 | `ShortcutInfoCompat` + `ShortcutForwardActivity` 中转 |
| 图标 | `manager/c.java`：目录 `cache/app_icons_v5`，键 `MD5(pkg_pkgHash_versionCode).png`，无时间清理（靠键变化淘汰） |
| 角标 | 华为/小米角标适配（`badge/`） |
| 悬浮窗 | `com.gbox.aidl.FloatViewParams` + **EasyFloat** 挂当前 Activity（`SYSTEM_ALERT_WINDOW` 仅清单声明、代码未使用） |
| 列表 | 首页“分节列表”：已安装 / 快捷工具 / 快捷 App 卡 / 企业专区 / 白名单提示 / 预置修复提示 |
| 运行态 | `isApplicationRunning`、`getRunningAppProcesses`、进程清理 |

#### 5.1 宿主 ↔ helper 的四条通道（实测）

| 通道 | 端点/方法 | 用途 |
|---|---|---|
| A（主） | `content://com.gbox.android.host_api` + `call("connect_host_action")`，交换 `host_binder_key` / `plugin_binder_key` | 宿主与插件互换 Binder（因为容器内进程无法直接 bind 宿主 Service） |
| B | `custom_event` / `custom_main_process_event` 两个 Provider | 服务进程 / 主进程两条独立事件总线 |
| C | `content://…check_env`（权限 `com.gbox.android.mg.checkenv` + `who==com.google.android.gms`） | microG 反查宿主环境（见 04 §5） |
| D | `updateinfo` / `updateappinfo`（exported） | 给 Play 商店用的更新信息（仅“要骗过真 Play”时才有意义） |

#### 5.2 两条“机制级”结论（复刻时最省事）

- **支付**：唯一通道是华为 IAP，且**参数两端分离**——建单提交 `amount/shopId`，支付后提交 `purchaseToken/externShopId`；唯一生效凭据是服务端返回的 `OrderVerifyResponse.isVip/expireDate`（不要信客户端回调）。
- **广告门控**：三门顺序 —— `VIP 免广` → `包黑白名单` → `次数+间隔(AD_Policy)`；`position 1/2/3/4/6` = splash/banner/interstitial/dialog/full_screen_interstitial。
  另注：`ad-manage/all` 接口**全仓无调用点**（预留/废弃），真正通道是 `ad/list`（回传本地曝光统计）。

---

### 6. 网络与后端

#### 6.1 域名分工

| 域名 | 用途 |
|---|---|
| `api.gboxlab.com` | 主 API（Retrofit baseUrl） |
| `api-bk.gboxlab.com` | 备份 API（host 回滚） |
| `www-bk.gboxlab.com` / `www.gboxlab.com` | 官网回滚 |
| `faq.gboxlab.com` | 帮助中心 H5（`<module>?id=&type=`） |
| `analysis.gboxlab.com/open/event/analysisLog` | 自建埋点 |
| `crash.gboxlab.com` | 崩溃上报 |
| `gbox-plugin2.oss-accelerate.aliyuncs.com` | 阿里云 OSS（插件/资源） |
| `1.1.1.1/dns-query` | DoH 兜底 |
| `play.google.com/store/apps/details?id=` | 抓 GP 详情页（伪装 Chrome UA，判断可装/地区） |

#### 6.2 三个必须实现的横切

1. **HostRollbackInterceptor**：按开关把主域名切到 `api-bk`/`www-bk`。
2. **DNS 优选**：`DnsStage` + 首选/兜底 DNS + 多 host 测速（限频）。
3. **统一 header 注入**：版本号、设备信息、地区/语言/时区、账号、网络类型、电量、`device_key/device_uuid`、`sdk_identifier`、`channel`，以及 `version` 与 `global_version` **双版本号**（用于配置/资源的独立灰度）。

#### 6.3 接口面（66 个方法，按类归纳）

| 类 | 代表路径 | 用途 |
|---|---|---|
| 配置/灰度 | `gbox/api/v2/configure/getConfigList`、`getDictDataList`、`getAppControlList` | 主配置、字典（机型/地区）、App 控制名单 |
| GMS 相关 | `gbox/api/configure/getMicroglist`、`gbox/api/app/gmsVersionCheck`、`gbox/api/device/updateGsfAndroidId` | microG 组件清单、三件套版本校验、GSF Android ID |
| 设备伪装 | `device/getDeviceTemplateInfo`、`device/updateDeviceTemplate`、`device/selectDeviceTemplate` | 机型模板下发/选择 |
| 应用可见性 | `app/onlyWhiteListApp`、`app-search/getAppSearch`、`mockAppList/list` | 白名单、搜索、**伪装系统包列表**（骗容器内应用的“已装”检测） |
| 更新 | `app/appUpgradeList`（gson + protobuf 双版）、`app/ignoreUpdateApp` | 三方更新、忽略列表 |
| 会员/支付 | `user/detail`、`shop/list`、`order/create`、`order/verifyPay` | 会员与订单 |
| 广告 | `ad-manage/all`、`ad/list` | 广告位与投放 |
| 帮助/工单 | `helpCenter/getHomeV2`、`helpCenter/searchFaqWithEsV2`、`ticket/add` | FAQ/自助/工单 |
| 资源 | `oss/stsToken`、`zip-resource/latest`、`x/js-resource/latest` | OSS 临时凭证、压缩资源包、JS 资源包 |

#### 6.4 四条上报通道

| 通道 | 内容 |
|---|---|
| 自建埋点 | 业务事件（`analysisLog`） |
| Bugly | Java/Native 崩溃 + 卡顿；外层是 `com.vmos.crashreport.sdk`，底层仍为腾讯 Bugly（`sdk/b.java:163-182`），`setUserId` + 13 项 `putUserData` |
| HMS Analytics | 华为生态归因/活跃 |
| 插件侧埋点 | helper 内 `VMOSAnalysis`，`GzipAESDataCipherEncoder` 加密上传 |

> 开源版：**全部去掉**，只保留本地日志与用户主动导出的诊断包（见 10 §4）。

---

### 7. 商业化（机制一览，不复刻）

| 模块 | 机制 |
|---|---|
| 会员 | `VipCenterActivity` 展示 `MemberInfo` + 商品列表；`order/create` → 华为 IAP → `order/verifyPay` → 刷新 |
| 支付 | `HuaweiPayActivity`（华为 IAP），服务端验签 |
| 广告 | 启动前全屏插屏：`BaseLaunchAppActivity.O()` 判断是否有广告 → 有则展示，回调后再 `N()` 启动容器实例；广告策略随 Activity 生命周期全代理 |
| 弹窗/引导 | 公告、评分、更新、新手蒙层（可编排步骤） |
| 推送 | 华为 Push（HCM token 上报 `device/hwSdkPushUser`） |

**对复刻的启示**：广告插入点在“启动路径”中间，砍掉商业化时必须把 `O() → N()` 直连，不要留空实现（否则会引入无谓延迟与崩溃点）。

---

### 8. 权限模型

三类归属（复刻时的关键判断）：

1. **宿主自用**：网络、前台服务、通知、`REQUEST_INSTALL_PACKAGES`、`QUERY_ALL_PACKAGES`、存储、悬浮窗、`PACKAGE_USAGE_STATS`。
2. **容器内应用代声明**：电话/短信/通讯录/定位/相机/麦克风/日历/传感器/账户/蓝牙/NFC —— 必须宿主先声明，因为虚拟应用的权限最终落在宿主 uid 上。
3. **SDK 带入**：华为 HMS/AGC、Bugly、OSS、Glide、PictureSelector 等（可整块移除）。

`PermissionSettingsActivity` + `permission_check_*`（20+ 类型）说明它把“容器内应用需要哪些权限”做成了**可解释、可一键跳转的向导页**，而不是直接弹系统框。

自定义权限：

| 权限 | 作用 |
|---|---|
| `com.gbox.android.mg.checkenv` | 保护 `CheckEnvProvider`；再叠加 `who == com.google.android.gms` 双重校验 |
| `com.gbox.android.permission.access` | 宿主导出组件的护栏 |
| `com.gbox.android.helper.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | helper 动态广播保护（AGP 生成） |

---

### 9. 帮助中心与诊断

- `helpcenter/`：**151 个 .java**（根 59 / viewmodel 33 / checker 26 / adapter 19 / fragment 14；smali 口径 863 个，因内部类折叠），17 个 Activity，其中 5 个步骤式自助页 `exported=true`，唯一 WebView 载体是 `FaqWebActivity`。H5 统一 `https://faq.gboxlab.com/<module>?id=&type=`（androidAuto、voice、obbPermission、airbnb、enterpriseAccount、dynamicModule…）。
- **自检/诊断**（`diagnosis_*` 32 条字符串）是产品化亮点：分五类检查——Google 账号、已装应用、权限、更新、工具配置；每类给“待处理 n 项”与跳转修复；结尾“Rate Now”。
- **FAQ 内容模型**是结构化的：每条 = 标题 + 若干 `(label, step_content, 可选按钮)`，最后“是否有帮助”。这比富文本 H5 好维护得多，**复刻时建议照抄这个模型**。

---

### 10. 复刻取舍

#### 必做（P0）

| 能力 | 最小实现 |
|---|---|
| 容器装载 + 多实例包名 | 复用自研容器（08） |
| 预置 GMS 安装 + 四层校验 + 静默修复（含“高版本短路”） | 照抄语义，重写实现 |
| 首启协议 + 环境准备流水线 + 进度反馈 | 照抄编排顺序 |
| 应用列表 / 启动 / 安装 / 卸载 | 容器 API + 简洁 UI |
| 权限向导 | `permission_check_*` 那张类型表就是需求文档 |

#### 可砍

广告、会员/支付、Bugly/HMS/华为 Push、阿里云 OSS、`updateinfo` Provider、企业账号专区。

#### 不要照抄

- `manager/a.java` 的 `activate_phone_time` / `tmp_file_accessed_time` / `nomedia_changed_time`（反模拟器真机指纹），且会被打进每个请求头。
- `MicroGForceInstallActivity`（369 KB 单文件状态机）→ 重写为小状态机 + 资源表。
- protobuf 生成类（用 schema 重新生成）。

---

### 11. 未解之谜

1. `RuntimeEnvironmentChecker.g()` 与 `PrepareEnvironmentManager.v()` 方法体被 jadx 判为溢出未展开 → 预置安装的精确循环/错误码/并行度未 100% 确认。
2. 多开上限未见硬编码，去重逻辑在 `viewmodels/`。
3. helper 与宿主的 Binder 方法级协议只知道 22 个 transaction 签名，参数语义未还原。
4. `assets/pubkey` 与 `clean_process.json` 的消费方未定位（前者疑为 native/容器侧校验公钥，后者是 Lottie 动画，命名误导）。

---

### 12. 证据索引

- 编排：`manager/y.java`（PrepareEnvironmentManager）、`utils/a2.java`（RuntimeEnvironmentChecker）
- 校验/修复：`manager/b0.java`、`manager/a0.java`
- 安装：`manager/v.java`、`activities/AppInstallerActivity.java`
- 网络：`http/q.java`、`http/c.java`（ApiService 66 方法）、`http/j.java`（header）、`http/a.java`（host 回滚）、`http/h.java`/`i.java`（DNS）
- 预置清单：`assets/preset_app_versions.json`
- helper：`.analysis/apktool-helper/`、`.analysis/jadx-helper/sources/com/gbox/**`
- 完整证据：`.analysis/reports/03-gbox-app.md`（63 KB，含逐行引用）

---


# 第七部分 microG 改造分析

> 对象：`MG-250952077.apk`（`com.google.android.gms`）、`MGC.apk`（`com.android.vending.mgc`）。
> 上游对照：microG GmsCore `HEAD f686900c`（2026-11-12）。
> 结论先行：**这是"外科手术式"的上游 microG 改造**——全树 17,583 个文件里只有 **4 个文件**碰宿主 ABI，但改了 3 处关键行为（版本常量、DroidGuard 云机化、Play 商店完整性短路），并新增了一个构建环境抽象 `AppEnv`。签名欺骗用的仍是**上游 microG 自带的 fake-signature 机制**，不是 GBox 发明的。

---

### 1. 基线与规模

| 项 | 值 |
|---|---|
| 基线 | microG GmsCore（Apache-2.0），`HEAD f686900c`，cronet `102.5005.125` |
| 规模 | `dex 41,482 类`、6 个 dex ≈ 51 MB |
| 模块对应 | `org/microg/gms` 子包与上游 `play-services-*` 一一对应（people 476、games 411、fido 384、auth 367、location 320、gcm 260、nearby 234、ui 184、maps 140、droidguard 121…） |
| 变体 | `play-services-location-core_gboxRelease`；资源包 `com.google.android.gms.virtual.gbox.R` |
| 版本 | `250952077` / `25.09.52 (092007-789889203)-gbox-0920` |

**改造密度**：`jadx` 全量 17,583 个文件里，只有 4 个文件出现宿主 ABI：
`AppEnv.java:78`、`ReportEvent.java:49/96`、`DroidGuardHandleImpl.java:106`、`Constants.java:11`。

---

### 2. 新增的“环境抽象”层（GBox 特有）

#### 2.1 `com.google.android.gms.common.utils.AppEnv`（上游无此文件）

```java
enum ENV { gbox, single, cjy }
isGbox() / isCjy() / isVirtual()
getHostAppPackageName()   // com.gbox.android 或 com.easy.abroad
```

含义：**同一份 microG 构建被多个宿主复用**（`com.gbox.android` 与 `com.easy.abroad`），环境靠 `AppEnv` 判定。这解释了为什么 `GXX_PACKAGE_NAME` 只有一处写死、而 `ReportEvent` 用运行期 `hostAppPackageName`。

#### 2.2 `Constants` 的三处改动

| 常量 | 上游 | GBox 版 |
|---|---|---|
| `GMS_VERSION_CODE` / `MAX_REFERENCE_VERSION` | `(BuildConfig.VERSION_CODE / 1000) * 1000` | **写死 `250952000`** |
| `GXX_PACKAGE_NAME` | 无 | `"com.gbox.android"` |
| `CJY_PACKAGE_NAME` | 无 | `"com.easy.abroad"` |
| 三条签名常量（`38918a45…`/`bd3242…`/`10321b…`） | — | **与上游完全一致，未改** |

#### 2.3 版本伪装是“构建期双写”，不是运行期伪造

- 清单二进制里：`25.09.52 (092007-789889203)-gbox-0920` / `250952077`（`apktool.yml`、`original/AndroidManifest.xml` 可证）；
- 代码里再写死 `250952000`（**同族、相差 77**，用于 `isGooglePlayServicesAvailable` 判定）。

任何用 `GmsCoreVersion` 判定的 SDK 都会认为“已装 25.09”。

---

### 3. 三处关键行为改造

#### 3.1 DroidGuard 云机化（最大改造）

```java
// DroidGuardHandleImpl.initWithRequest()
1) 向宿主取 4 个配置：switch / jwt_token / service_url / token_exp   // HostAppConfigUtil
2) switch 且 token 有效 → 走新增的 NetworkDroidGuardHandleImpl：把请求发到 service_url，远端返回 verdict
3) 失败 → 回落 Embedded（本地实现）
日志字面量：「执行云机方案」/「执行本地方案」
```

意义：SafetyNet/Play Integrity 的 `droidguard` 判定被搬到“云机”（GBox 自己的服务器侧），从而在**没有真实 GMS** 的情况下也能拿到“通过”的 verdict。

> 这是 GBox 最“灰”的一块：它不是伪造本地结果，而是**在自家服务器上跑真实 DroidGuard 流程**。OpenGBox 不实现（见 10 §3）。

#### 3.2 Play 商店完整性“专门打洞”

```java
// DroidGuardHandleImpl:168-171, 216-219
if (AppEnv.isGbox() && packageName.equals("com.android.vending")
        && flow ∈ {"play_verdict_registry", "pia_express"}) {
    initWithRequest → 返回空；snapshot() → return new byte[0];
}
```

即：**只对 Play 商店的两个 integrity flow 返回空快照**，让 Play 商店的完整性检查“无从判定”而不是“判定失败”。
这是“Play 商店能在容器里活下去”的关键一行。

#### 3.3 业务化让路

| 改造 | 作用 |
|---|---|
| `McsService.gboxClearCheckIn()` | `isGbox()` 时清 GCM checkin，避免多容器共用 android-id 导致推送异常（日志 `checkin Clear for gbox:`） |
| 定位三处 `isGbox()` 分支 | 弹窗直接显示 “GBox”、跳过系统定位设置校验 |

---

### 4. 宿主 ABI（4 个文件里的 3 个调用点）

| 位置 | 行为 |
|---|---|
| `AppEnv.java:78` | `ContentResolver.call("content://com.gbox.android.check_env", "check_env", null, {who=com.google.android.gms})` → 取 `platform / channel / package_name` |
| `ReportEvent.java:96` | `call("content://" + hostAppPackageName + ".check_env", "mg_event", …)` → 事件上报宿主（宿主侧转 `analysis.c.s5.o`，`get_token_time` → `compact.k.d()`） |
| `ReportEvent.java:49` | `call("content://com.easy.abroad.check_env", "whatsapp_track_event", …)`（写死另一个宿主） |
| `DroidGuardHandleImpl.java:106` | `call("content://com.easy.abroad.check_env", …)` |

宿主侧配套（GBox 主 APK）：

```
<permission android:name="com.gbox.android.mg.checkenv" protectionLevel="signatureOrSystem"/>
<provider android:name=".provider.CheckEnvProvider"
          android:authorities="com.gbox.android.check_env"
          android:exported="false"
          android:permission="com.gbox.android.mg.checkenv"/>
```

**签名绑定**意味着：伪 GMS 必须与宿主同 key，或由容器放行该权限（容器确实放行了，见 04 §2.3 的权限分流）。

---

### 5. 签名欺骗：上游自带，不是 GBox 发明

| 项 | 事实 |
|---|---|
| 机制 | microG 上游的 `fake-signature` 模块：`FAKE_PACKAGE_SIGNATURE` 权限 + `<meta-data android:name="fake-signature">` / `other-signature` |
| 指纹库 | `AAAA*` 377 条 + `NAVI*` 108 条（与上游条目数一致） |
| 华为适配 | `com.huawei.signature.diff` 三件套（与 GBox 宿主里的 `hwDiffSignature.xml` 呼应） |
| 证书 | 值是 AOSP 测试 key（`CN=Android,O=Google Inc.`），与上游**逐字节相同** |

即：**在“microG 装成系统应用/被授予 FAKE_PACKAGE_SIGNATURE”时，签名欺骗由 microG 自己做**；在容器场景里，这套机制并不是 Play 能跑的原因（见 04 §4.2 的实测：Play 不校验 GMS 签名）。GBox 宿主层只对华为地图 SDK 做了“定向签名替换”。

---

### 6. MGC（microG Companion）

| 项 | 值/事实 |
|---|---|
| 包名 | `com.android.vending.mgc`（上游 `vending-app` 的 namespace 就是 `com.android.vending`，与真 Play 冲突，必须改名） |
| 改名位置 | 构建期 `applicationId` + 清单；dex 内 “mgc” 仅 1 次、“gbox” 0 次 |
| **面被裁剪** | 只保留 `IntegrityService` / `ExpressIntegrityService`、`SettingsProvider`、`AskPermissionActivity`、`GoogleApiActivity`、华为签名 diff；**删掉了** `InAppBillingService`、`licensing.LicensingService`、`CHECK_LICENSE`、`MarketIntentRedirect`/深链、`GrantFakeSignaturePermissionActivity`、WorkApps、`installer.*`、`SplitInstallService`、`AssetModuleService` |
| 权限改动 | `com.android.vending.BILLING` 的 `protectionLevel` 从 `instant|normal` 改为 **`instant`** |

含义：GBox 只要 MGC 充当“Play 的配套包/完整性服务端”，**不需要它提供内购**（内购交给真 Play）。
副作用：容器内应用的内购走真 Play，而真 Play 在容器里能否完成购买取决于账号与地区——这也是 GBox 内购体验差的根因之一。

---

### 7. GMS 服务面：完整保留（这是“被接受”的基础）

清单与上游 `play-services-core` 逐条对应，未被削减：

- 权限：`com.google.android.c2dm.permission.RECEIVE`(normal) / `SEND`(signature|privileged)、`com.google.android.gsf.permission.READ_GSERVICES`、`com.google.android.gtalkservice.permission.GTALK_SERVICE`、`GOOGLE_AUTH{,.cp,.local,.mail,.writely}`、`AD_ID`、`CAR_*` 等；
- authority：`com.google.android.gsf.gservices`、`com.google.settings`、`subscribedfeeds`、`com.google.android.gms.fileprovider`；
- 清单内预置开关：`checkin / gcm / droidguard / safetynet / vending_*` 全为 `true`（装机即用，不需要用户在 microG 设置里手动开）。

---

### 8. 意外发现：MG 内嵌华为 HMS + 华为地图

| 项 | 规模 |
|---|---|
| `com.huawei.hms` | 2,832 类 |
| `com.huawei.map` / `com.huawei.secure` | 131 / 165 类 |
| 原生库 | `libmap.so`（9.86 MB） |
| 资源 | `agconnect-services.json`、`hmsrootcas.bks`、`Huawei_POI_*.json` |
| 清单 | `<package android:name="com.huawei.hms"/>`、`maps:6.15.1.318` |
| 代码耦合 | `org.microg.gms.maps` 共 38 类，其中 **17 类引用 `com.huawei`** |

含义：**microG 的 Maps 模块在这份构建里被替换为“华为地图”实现**（中国大陆可用性动机：Google 地图在国内不可用，华为 Map Kit 可用）。
这是 GBox 的一个“中国特色改造”，对开源复刻的价值有限（除非目标市场是国内）。

---

### 9. 改造点清单（每条：改动 / 证据 / 复刻是否必须）

| # | 改动 | 证据 | 复刻建议 |
|---|---|---|---|
| 1 | 构建期写死版本（清单 `250952077` + 代码 `250952000`） | `apktool.yml`、`Constants.java` | 不 fork 也可：容器 PM 报数即可 |
| 2 | 新增 `AppEnv`（gbox/single/cjy） | `common/utils/AppEnv.java` | 可选 |
| 3 | DroidGuard 云机化（远端 verdict） | `DroidGuardHandleImpl.initWithRequest` + `NetworkDroidGuardHandleImpl` | **不做**（合规红线） |
| 4 | Play 商店 integrity 短路（返回空快照） | `DroidGuardHandleImpl:168-171/216-219` | 视目标：若不自带 Play，不需要 |
| 5 | 宿主环境查询 `check_env` | `AppEnv.java:78` | 可选 |
| 6 | 事件上行 `mg_event` | `ReportEvent.java:96` | **不做**（零上报原则） |
| 7 | GCM checkin 清理 | `McsService.gboxClearCheckIn()` | **必须**（等价能力） |
| 8 | 定位让路（弹窗/跳过校验） | 三处 `isGbox()` | 可选 |
| 9 | MGC 改名 | 构建期 applicationId | **必须**（若要同时装真 Play） |
| 10 | MGC 裁掉 billing/licensing | 组件缺失 + `BILLING` 权限改 `instant` | 视需求（我们希望保留 billing 兼容） |
| 11 | 内嵌华为 HMS/地图 | 类数 + `libmap.so` + `maps:6.15.1.318` | **不做**（国内特化，体积巨大） |
| 12 | 清单预置开关全 true | `play-services-core` 清单 | **建议保留**（减少用户配置） |
| 13 | 签名常量未改 / fake-signature 沿用上游 | `Constants.java` + 指纹库条目数 | 沿用上游，不自造 |

---

### 10. 对 OpenGBox 的路线建议（两种，按目标选）

#### 路线 A（推荐）：不 fork，容器层适配

```
官方 microG Release APK（记录版本号）
        ▲
        │ 容器 PM 应答表：报 versionCode/versionName/FLAG_SYSTEM
        │ accounts 桥：getAuthToken
        │ （可选）checkin 清理：通过 microG 的 ContentProvider/广播触发
        └── core-gmscompat
```

优点：microG 随官方升级；我们只维护“兼容层”。缺点：无法处理 Play Integrity 类强校验（但那本来就是非目标）。

#### 路线 B：fork（只在需要“Play 商店 + 完整性通过”时）

按上游打 9 个补丁（来自本次分析的可复现序列）：

1. `Constants`：写死 `GMS_VERSION_CODE`（可选）；
2. 加 `AppEnv`（宿主环境抽象）；
3. 加 `HostAppConfigUtil` + DroidGuard 远端分支（⚠️ 合规敏感）；
4. Play 商店 integrity 短路（⚠️ 合规敏感）；
5. `mg_event` 上行（❌ 我们不做）；
6. checkin/定位让路；
7. vending 改名 + 裁剪；
8. 同 key 签名 + `FAKE_PACKAGE_SIGNATURE` 授权；
9. 清单预置开关（c2dm/gcm/droidguard/safetynet/vending 全 true）。

> 除 6/3/4 外，其余都可作为“兼容性补丁”接受。是否走 B 取决于产品是否必须内置 Play 商店。

---

### 11. 未解之谜

1. `AppEnv` 用 `com.gbox.android.check_env`，但 `DroidGuard`/`ReportEvent` 写死 `com.easy.abroad.check_env`——是“同厂产品共用构建的脏代码”，还是 vlite 对 authority 做了别名重写，未验证。
2. `NetworkDroidGuardHandleImpl` 的远端协议（端点/请求体/TLS pinning）未展开，仅知吃 `service_url + jwt_token`。
3. `HostApiServiceProvider` 的 AIDL 方法表未展开（只确认清单与 authority）。
4. 华为 HMS 的确切用途（顶 Maps 还是兼顶 GCM/风控）：证据到“包声明 + maps 模块版本 + 17/38 类引用”，未取证调用链。
5. 未做 41,482 类 vs 上游的逐类 diff（只做了“宿主 ABI 字符串”与“模块结构”两个尺度的对照）。

---

### 12. 证据索引

| 结论 | 证据 |
|---|---|
| 版本/包名 | `aapt dump badging MG-250952077.apk`、`apktool-mg/apktool.yml`、`original/AndroidManifest.xml` |
| 宿主 ABI | `.analysis/jadx-mg/sources/com/google/android/gms/common/utils/AppEnv.java:78`；`org/microg/gms/utils/ReportEvent.java:49,96`；`org/microg/gms/droidguard/core/DroidGuardHandleImpl.java:106,168-171,216-219`；`org/microg/gms/common/Constants.java:11` |
| checkin 清理 | `org/microg/gms/gcm/McsService.java:141,183` |
| MGC 裁剪 | `apktool-mgc/AndroidManifest.xml`（组件缺失 + `BILLING` `instant`） |
| 华为 HMS | `MG` dex 类统计、`libmap.so`、`agconnect-services.json`、清单 `<package com.huawei.hms>` |
| 上游对照 | `.analysis/upstream/GmsCore/`（HEAD `f686900c`） |
| 全量字符串 | `.analysis/raw/mg_gbox_strings.txt`（13 条命中） |

---


# 第八部分 开源仿制总体设计

> 本文是“要做什么、怎么分层、接口长什么样”的总设计。路线图见 09，风险与许可见 10，验收见 11。
> 代号：**OpenGBox**（与 GBox 无代码关系，仅目标一致：在无 GMS 设备上跑依赖 GMS 的应用）。

---

### 1. 目标与非目标

#### 1.1 目标

| # | 目标 | 验收口径 |
|---|---|---|
| G1 | 在**没有 Google 服务**的 Android 设备上，让依赖 GMS 的普通应用可安装、可启动、可登录 Google 账号 | 基准应用集（见 11）安装成功率 ≥ 95%，启动成功率 ≥ 90% |
| G2 | 容器内应用与宿主、与其他容器应用**数据/组件/进程隔离** | 同包名多开互不干扰；容器内文件不出容器目录 |
| G3 | **开源可复现**：一条命令可构建出可安装的 APK；不含任何需授权/不可再分发的二进制 | 仓库 CI 产物可直接安装；`LICENSES/` 完整 |
| G4 | **合规**：不内置 Google Play 商店、不代理/劫持 Google 流量、不提供任何规避平台风控的能力 | 法律审查清单逐条通过（见 10） |
| G5 | 可维护：GMS 版本、Android 版本升级时只需改“兼容层”，不改内核 | 兼容层单独模块 + 配置化 |

#### 1.2 非目标（明确不做）

- 不做“应用多开商业化”（不收费、不埋点、不采集用户应用数据）。
- 不做反检测/过风控（不做机型伪装以绕过 App 风控、不做设备指纹伪造用于欺诈）。
- 不内置、不再分发 Google Play 商店 APK（专有软件）。
- 不实现 Google 账号的“共享/池化”登录（不碰账号买卖灰产）。
- 不提供 GMS 之外的第二套“假服务”去欺骗金融类 App。

---

### 2. 技术选型（含被否方案与原因）

#### 2.1 容器内核

| 候选 | 许可 | 状态 | 结论 |
|---|---|---|---|
| **自研 minimal container** | 自有（Apache-2.0） | — | ✅ **选它** |
| VirtualApp（asLody 开源版） | GPL-3.0（开源版）/ 商业授权（新版） | 2017 停更；厂商（山东盒一/济宁罗盒）持续对未授权使用者起诉 | ❌ 代码同源风险最高，法律与工程双输 |
| VirtualXposed / Space / BlackBox 系 | GPL-3.0 / 已撤库 | VA 衍生 | ❌ 上游停更，且仍属 VA 衍生作品 |
| DroidPlugin（奇虎360） | Apache-2.0 | 停更（≈Android 8） | ❌ 版本太旧 |
| RePlugin / VirtualAPK / Atlas | Apache-2.0 | 活跃度不一 | ❌ 是“插件化框架”（宿主与插件需协同编译），不是“装任意 APK”的容器 |
| Android 原生方案（工作资料 / 多用户 / Shizuku） | 系统 | 稳定 | ⚠️ 作为**降级方案**保留：无需自研容器，但要求设备支持工作资料或用户授权，且无法伪造 GMS |

> **重要事实（写入合规基线）**：VirtualApp 的 README 明确声明“未经授权用于内部使用、商业牟利或上传应用市场将追究刑责”，并且该公司在 2020 年起已有实际起诉案例；同时 2021 年国内“GPL 第一案”确认 VirtualApp 开源版受 GPL-3.0 约束。两条结论不矛盾：**用 VA 开源代码必须整体 GPL-3 并开源，且仍可能被起诉**。因此自研是唯一干净路线。

#### 2.2 GMS 后端

| 候选 | 许可 | 结论 |
|---|---|---|
| **官方 microG GmsCore**（`com.google.android.gms`） | Apache-2.0 | ✅ 选它，**不 fork**，以“兼容垫片”适配 |
| microG Companion（`com.android.vending.mgc`） | Apache-2.0 | ✅ 可选，提供设置/自检 UI |
| 自研 GMS 实现 | — | ❌ 工作量无上限（GMS 面太大） |

**关键设计：不改 microG 二进制。** GBox 的做法是 fork microG 改版本号（`25.09.52-gbox-0920`），代价是每次 microG 升级都要重新合并。我们改为：

```
microG 原样安装（versionCode 是它自己的 0.3.x）
        ▲
        │ 容器在 PackageManager 层“报数”
        │ getPackageInfo("com.google.android.gms").versionCode → 250952077（可配置）
        │ .signatures → Google 证书字节（仅用于通过比对，不涉及私钥）
        └── 由 core-gmscompat 的 FakePackageManager 提供
```

好处：microG 可随时升级；坏处：需要 PackageManager 应答表做得足够真（见 2.4）。

#### 2.3 商店与下载

| 候选 | 许可 | 结论 |
|---|---|---|
| **Aurora Store 的 `gplayapi`**（Play 协议客户端） | GPL-3.0 | ✅ 作为**独立可选模块**引入（保持 GPL 边界清晰），提供“搜/详情/下载/更新” |
| 用户自备 Play 商店 APK（侧载） | 专有 | ✅ 支持但不分发；文档指导用户自行安装 |
| 自研 Play 协议客户端 | 自有 | ⚠️ 备选：工作量约 2 人月，且要跟协议变化 |

许可边界（重要）：`store/` 模块以 GPL-3.0 单独发布（独立 APK 或独立进程/独立仓库），主程序 Apache-2.0，通过 AIDL/Intent 解耦，避免 GPL 传染主工程。

#### 2.4 兼容垫片（core-gmscompat）

这是整个项目**技术含量最高**的模块，等价于 GBox 的 `com.vlite.sdk.gms` + 宿主账号服务：

1. **FakePackageManager**：对 `com.google.android.gms` / `com.android.vending` / `com.google.android.gsf` 等包，返回伪造的 `PackageInfo`（versionCode / versionName / flags=FLAG_SYSTEM / firstInstallTime）、`ApplicationInfo`、`ServiceInfo` 列表；对第三方包返回真值。
   **签名默认不伪造**：只在命中“按调用方白名单”时（例如华为地图 SDK 的特定调用栈）才替换 `signatures`——GBox 的实测证明全局伪签没必要且有风险（见 04 §4.2）。
2. **Binder 身份改写**：应用调 GMS 的 Binder 时，`Binder.getCallingUid()` 会是宿主 uid，microG 侧会做 uid→包名反查而失败；需要在 transact 期间注入虚拟 uid/pid（GBox 的 `gms/proxy/*` 就是干这个）。
3. **AccountBridge**：容器内 `AccountManager` 的 `getAuthToken` 转发到 microG 的 authenticator；token 缓存按 `(account, type, uid)` 隔离。
4. **GMS 模块声明表**：第三方 SDK 会 `queryIntentServices` 找 GMS 的特定服务（如 `com.google.android.gms.auth.api.signin.service.START`）。应答表要覆盖常见模块（auth、games、location、maps、gcm、cast、wallet、nearby、phenotype、droidguard…），不存在的模块要“优雅缺失”（返回空而不是抛异常）。

#### 2.5 构建与工程

- 语言：Kotlin（宿主/内核 Java 层）+ C/C++（native hook，基于 ByteHook）。
- 构建：Gradle 8.x + AGP 8.x，`minSdk 26`（放弃 5.x，减少适配面）、`targetSdk 34`（容器宿主 targetSdk 低一档更省事，但商店上架要求高，需权衡）。
- 架构：单 APK，arm64-v8a + armeabi-v7a 双 ABI。
- CI：GitHub Actions，`./gradlew assembleRelease` + 单元测试 + lint + 许可证扫描（`licensee`/`reuse`）。

---

### 3. 模块划分

```
OpenGBox/
├── app/                         # 宿主 UI（Jetpack Compose）
│   ├── ui/                      # 应用列表、安装、设置、诊断
│   └── service/                 # 前台服务、通知、快捷方式
├── core/
│   ├── api/                     # 对外 Kotlin 接口 + 数据模型（无实现依赖）
│   ├── container/               # 容器内核（server + client + stubs 生成）
│   ├── native/                  # CMake：bhook 封装、IO 重定向、属性拦截
│   ├── gmscompat/               # 兼容垫片（FakePM / Binder 身份 / AccountBridge）
│   └── integrity/               # 完整性校验兼容（扫描 / 策略 / 远程代签，见 docs/12）
├── preset/                      # 预置包管理：microG 下载、校验、安装、版本策略
├── store-client/                # 可选：Play 协议客户端（GPL-3 边界）
├── helper/                      # 伴生 APK：文件/账号/网页选择器
├── device-profiles/             # 设备信息模板（JSON，见附录 B）
├── docs/                        # 本文档集
└── tools/
    ├── stubgen/                 # 生成 Stub 组件类 + Manifest 片段
    ├── compat-matrix/           # 兼容性测试编排
    └── log-collector/           # 用户侧日志收集（脱敏）
```

依赖方向（严格单向，便于许可证隔离）：

```
app ──▶ core/api ◀── core/container
 │         ▲                ▲
 │         └── core/gmscompat┘
 ├──▶ preset ──▶ core/api
 └──▶ store-client（若编译进来）──▶ core/api
```

---

### 4. 关键接口契约

#### 4.1 容器 API（`core/api`）

```kotlin
interface Container {
    /** 安装 APK（支持 base + splits），返回安装结果与新分配的 virtual uid */
    suspend fun install(apk: List<File>, userId: Int = 0, opts: InstallOptions = InstallOptions()): InstallResult
    suspend fun uninstall(pkg: String, userId: Int)
    suspend fun launch(pkg: String, userId: Int = 0, component: ComponentName? = null): LaunchResult
    suspend fun list(userId: Int): List<InstalledApp>
    fun createUser(name: String): Int
    fun deleteUser(userId: Int)
    /** 设备信息模板：影响 Build.* / 属性 / 网络 CountryIso / 时区 */
    fun setDeviceProfile(userId: Int, profile: DeviceProfile)
    fun setPermissionPolicy(userId: Int, pkg: String, policy: PermissionPolicy)
    val events: Flow<ContainerEvent>   // 安装/启动/崩溃/进程死亡
}

data class InstallResult(val ok: Boolean, val virtualUid: Int, val error: InstallError?)
data class InstalledApp(
    val pkg: String, val label: String, val versionName: String, val versionCode: Long,
    val userId: Int, val virtualUid: Int, val abi: Abi, val installedAt: Long,
    val flags: Int, val icon: ByteArray?
)
```

#### 4.2 兼容垫片 API（`core/gmscompat`）

```kotlin
interface GmsCompat {
    /** 伪造应答表的唯一入口：所有 PackageManager 查询都过这里 */
    fun resolvePackage(pkg: String, flags: Int, userId: Int): PackageInfo?
    fun resolveApplication(pkg: String, flags: Int, userId: Int): ApplicationInfo?
    fun resolveServices(pkg: String, userId: Int): List<ServiceInfo>
    /** GMS 版本/签名策略，可热更新（本地 JSON，不联网） */
    fun applyProfile(profile: GmsProfile)
}

data class GmsProfile(
    val gmsPackage: String = "com.google.android.gms",
    val gmsVersionCode: Long = 250952077,
    val gmsVersionName: String = "25.09.52 (092007-789889203)",
    val gmsSignatures: List<String>,          // SHA-256，证书字节由内置 DER 提供
    val vendingVersionCode: Long = 84001300,
    val modules: Set<GmsModule>               // AUTH, GAMES, LOCATION, GCM, MAPS, CAST, WALLET…
)
```

#### 4.3 账号桥 API

```kotlin
interface AccountBridge {
    fun accountsOfType(type: String, uid: Int): List<Account>
    fun getAuthToken(account: Account, tokenType: String, uid: Int, opts: Bundle?): TokenResult
    fun invalidateToken(account: Account, tokenType: String, uid: Int)
    /** microG 侧回调：某虚拟 App 被卸载时清理其 token 缓存 */
    fun onPackageRemoved(pkg: String, uid: Int)
}
```

#### 4.4 商店客户端 API（可选模块，跨进程）

```kotlin
// store-client 以独立 APK/服务提供，主程序通过 AIDL 调用，保持 GPL 边界
interface IStoreService {
    fun search(query: String, locale: String): List<StoreApp>
    fun details(pkg: String): StoreAppDetail
    fun download(pkg: String, vc: Long, dest: String): DownloadHandle
    fun cancel(handle: String)
}
```

---

### 5. 运行期数据布局

```
/data/data/<host>/files/container/
├── users.json                      # 用户表：id/name/createdAt
├── users/0/
│   ├── apps.json                   # 安装登记（pkg → 槽位、virtualUid、flags、splits）
│   ├── apps/<pkg>/
│   │   ├── base.apk
│   │   ├── split_config.arm64_v8a.apk
│   │   ├── lib/                    # 解压出的 so
│   │   └── meta.json               # 签名、abi、targetSdk、首次安装时间
│   ├── data/<pkg>/                 # 虚拟 /data/data/<pkg>（IO 重定向目标）
│   ├── external/<pkg>/             # 虚拟 /sdcard/Android/data/<pkg>
│   └── profile.json                # 设备信息模板
└── cache/                          # 图标、dexopt 产物
```

约定：

- **虚拟 uid** 从 `10000` 起分配（与系统 app uid 段错开），仅用于 `Binder` 身份与 `getCallingUid` 的伪造，不参与 Linux 权限。
- **槽位**（slot 1..64）与用户/包解耦：`(slot) ⇄ (userId, pkg)` 运行期映射，进程名 `:vapp<slot hex>`。
- 所有路径以 `users/<userId>/…` 为根，**native 层只认这个根**，其余一律拒绝重定向（防目录穿越）。

---

### 6. “伪造”的正确姿势（与 GBox 对齐的部分）

| 伪造对象 | 做法 | 不做的事 |
|---|---|---|
| 包存在性 | FakePackageManager 应答表 | 不真的把 microG 装到系统 |
| 包签名 | 返回内置的 Google 证书 **DER 字节** | 不伪造签名验证结果给金融/DRM 类应用 |
| 版本号 | 应答表 + microG 自报版本双保险 | 不修改 microG 二进制（可维护性优先） |
| 调用身份 | transact 期间 `restoreCallingIdentity(uid<<32|pid)` | 不伪造 SELinux 上下文 |
| 设备信息 | `Build.*` + `__system_property_get` + `Settings.Secure` 三层一致 | 不做“过风控”的深度指纹伪造（明确非目标） |
| 网络国家/时区 | 容器级 Locale/CountryIso（影响 Play 区域） | 不代理流量、不改 DNS |

---

### 7. 与 GBox 的差异表（对外说明用）

| 维度 | GBox | OpenGBox |
|---|---|---|
| 容器内核 | 自研 vlite（闭源，混淆） | 自研，Apache-2.0，可审计 |
| microG | fork 改版本号，随包分发 | 官方 microG，运行期由兼容层报数 |
| Play 商店 | 随包内置 58 MB 的 Play 商店 | 不内置；用户自装或使用 Aurora |
| 下载管线 | 自研 Play 协议客户端 | 复用 Aurora gplayapi（GPL 模块隔离） |
| 账号 | 宿主自建 AccountManager 服务 | 同上思路，开源实现 |
| 商业化 | VIP/广告/华为支付/埋点/Bugly | 无 |
| 隐私 | 上报 analysis/crash 域名 | 默认零上报，日志本地留存、用户可导出 |
| 体积 | 118 MB（含 106 MB 预置包） | 目标 < 15 MB（预置包按需下载） |

---

### 8. 结论

1. **技术上完全可复刻**：GBox 的护城河是“容器 + GMS 兼容层 + 预置包”的工程组合，不是不可复现的算法。
2. **法律上必须换路线**：不复用 VirtualApp 系代码、不分发 Play 商店、不做风控绕过。
3. **工程上要克制**：先做“能让 20 个常用 App 跑起来”的最小闭环，再谈 100 槽位、PIP、多用户这些“规模化”特性。
4. **可维护性优先**：把“GMS 版本策略”做成配置而不是 fork，这一条决定了项目能不能活过两年。

---


# 第九部分 实施路线图与里程碑

> 以“2–3 人全职 + 1 名兼职逆向”为基准估算；时间为相对周（W1 起）。
> 每个里程碑都必须有**可演示产物**和**可量化退出标准**，否则不许进下一个阶段。

---

### 0. 阶段划分

```
P0 可行性验证   W1–W4    证明“自研容器 + microG”这条路能跑通
P1 最小闭环     W5–W14   装/启/跑通 5 个基准 App，含 1 个 GMS 依赖应用
P2 兼容扩展     W15–W24  20+ 应用、7 组系统服务 Hook、native IO 重定向完整
P3 商店与体验   W25–W32  商店客户端、安装/更新/多开、UI 完备
P4 稳定与发布   W33–W40  兼容性攻坚、性能、文档、首发
```

总工期约 **9–10 个月**到 1.0。若只有 1 人全职，按 1.8 倍折算（≈16 个月）。

---

### 1. P0 可行性验证（W1–W4）

| 任务 | 产出 | 估时 | 依赖 |
|---|---|---|---|
| T0.1 搭建工程骨架（Gradle 模块、CI、代码规范） | 空壳可编译 APK | 3d | — |
| T0.2 建 Stub 生成器：`Activity01..N` / `Service01..N` / `Provider01..N` + Manifest 片段自动生成 | `tools/stubgen`，1 条命令改槽位数 | 5d | T0.1 |
| T0.3 动态代理 Hook 框架（IBinder 代理 + 方法拦截 before/after） | `core/container/hook` 最小实现 + 单测 | 5d | T0.1 |
| T0.4 Instrumentation 代理 + 类加载器替换：能加载外部 APK 的 Activity 并显示 | 能启动一个空壳 APK 的 Activity | 6d | T0.2,T0.3 |
| T0.5 native 层：ByteHook 接入 + `open/openat/stat` 三个函数的路径重定向 POC | 日志证明路径被改写 | 6d | T0.1 |
| T0.6 官方 microG 装入容器并启动其设置页 | 截图 + 日志 | 3d | T0.4 |

**退出标准**：把一个**第三方无 GMS 依赖的 APK**（如 F-Droid 上的开源小应用）装进容器、启动、完成一次文件写入（验证重定向）、正常退出；microG 设置页可打开。

---

### 2. P1 最小闭环（W5–W14）

| 任务 | 产出 | 估时 |
|---|---|---|
| T1.1 PMS Hook：`getPackageInfo/getApplicationInfo/queryIntent*` 应答表（真包 + 虚拟包） | 容器内 `PackageManager` 自洽 | 8d |
| T1.2 AMS Hook：`startActivity/startService/bindService/registerReceiver` 重定向到 Stub | 组件跳转可用 | 8d |
| T1.3 虚拟 Context/Resources/AssetManager：`getPackageName/getFilesDir/getResources` 正确 | 应用不再因路径/资源崩溃 | 6d |
| T1.4 安装器：base+splits 解析、签名校验、lib 解压、dexopt 触发 | 支持 90% 常见 APK | 8d |
| T1.5 进程管理与槽位分配、进程回收策略 | 同时运行 3 个应用不互杀 | 5d |
| T1.6 权限模型：容器内权限授予（虚拟授权不触达系统） | 应用请求权限不弹系统框 | 6d |
| T1.7 GMS 兼容垫片 v1：版本号/签名伪造 + AUTH 模块应答 | **1 个 GMS 依赖应用（如 YouTube Vanced 类替代品或开源 GMS 客户端）能通过检测** | 10d |
| T1.8 基准应用集第一轮跑测（5 个） | 跑测报告 | 5d |

**退出标准**：
- 5 个基准应用中 ≥ 3 个可正常使用；
- 至少 1 个应用完成 Google 账号登录（microG 授权流程走通）；
- 无“一启动就崩”的必现问题。

---

### 3. P2 兼容扩展（W15–W24）

| 任务 | 产出 | 估时 |
|---|---|---|
| T2.1 系统服务 Hook 全覆盖：AppOps / UserManager / Location / Connectivity / Wifi / NetworkScore / StorageStats / Notification / JobScheduler / Shortcut / Bluetooth | 7 组 Hook 完整 | 15d |
| T2.2 native 完整 IO 重定向：`open/openat/openat2/fopen/fstat/stat/lstat/access/readlink/rename/unlink/mkdir/mmap/execve` + `__system_property_get` | 路径/属性双通 | 12d |
| T2.3 Binder 身份改写（虚拟 uid/pid 注入），修复第三方 SDK 的 `getCallingUid` 反查失败 | `core/gmscompat/binder` | 8d |
| T2.4 AccountBridge 完整：多账号、token 缓存/失效、权限隔离 | 3 个应用同时登录不同账号 | 10d |
| T2.5 通知/前台服务/画中画/横竖屏/对话框形态 | 4 种 Stub 形态可用 | 8d |
| T2.6 多用户（多开）与数据隔离 | 同包 3 开 | 6d |
| T2.7 崩溃治理：xCrash 接入、崩溃聚类、Top10 修复 | 崩溃率 < 2%/会话 | 持续 |
| T2.8 基准应用集扩到 20 个 | 兼容矩阵 v1 | 8d |

**退出标准**：20 个基准应用安装成功率 ≥ 90%、启动成功率 ≥ 85%；连续使用 30 分钟无 ANR；容器内文件零泄漏到宿主目录。

---

### 3.5 P2.5 完整性校验兼容（与 P2 并行，计划变更新增）

> 背景：Play Integrity / SafetyNet 已成为“应用能否正常使用”的硬门槛，原方案把它列为非目标，
> 现调整为必须支持项（方案见 `docs/12`）。

| 任务 | 产出 | 估时 |
|---|---|---|
| T2.5.1 校验扫描：dex 字符串特征识别（Integrity / SafetyNet / DroidGuard / KeyAttestation / LVL / Widevine） | 详情页“检测完整性校验” | 3d |
| T2.5.2 策略框架：直通 / 远程真机代签 / 本地桩 + 设置页 | `core/integrity` 可用 | 4d |
| T2.5.3 Binder 层接管 `IntegrityService` / `ExpressIntegrityService`（依赖 T2.3 的 binder 代理） | 请求可被策略处理 | 8d || T2.5.4 远程代签服务端参考实现（真机 + Play Integrity API + 一次性 nonce） | 可自建的 sample server | 5d |
| T2.5.5 端到端验收：3 个基准应用（游戏 / 流媒体 / 工具） | 验收报告 | 5d |

**退出标准**：宿主有 GMS 时，直通可让基准应用全部通过；无 GMS 时，远程代签可让其中 ≥ 2 个通过；
本地桩仅用于测试并在 UI 明确标注。

---

### 4. P3 商店与体验（W25–W32）

| 任务 | 产出 | 估时 |
|---|---|---|
| T3.1 商店客户端选型落地（Aurora `gplayapi` fork 为独立模块/独立 APK） | 能搜索/详情/下载/更新 | 12d |
| T3.2 下载→安装→启动一体化（含 OBB/splits） | 一键安装 | 8d |
| T3.3 宿主 UI：应用列表、安装进度、设置（设备信息/区域/权限/存储）、诊断页 | Compose UI | 15d |
| T3.4 伴生 helper APK：文件选择、账号选择、内置浏览器 | 容器内“拉不起系统 UI”场景兜底 | 8d |
| T3.5 预置包管理器：microG 下载/校验/升级（不内置 Play） | 首次启动引导流程 | 6d |
| T3.6 设备信息模板库（10 个主流机型 Profile） | JSON + 校验器 | 4d |

**退出标准**：新用户从安装 APK 到跑起第一个 GMS 应用 ≤ 5 步、≤ 3 分钟；商店下载安装成功率 ≥ 90%。

---

### 5. P4 稳定与发布（W33–W40）

| 任务 | 产出 |
|---|---|
| T4.1 兼容性攻坚：Top 50 应用逐个过 | 兼容清单（可用/部分可用/不可用 + 原因） |
| T4.2 性能：冷启动、内存、功耗、容器初始化耗时 | 冷启动 ≤ 1.5× 原生；内存增量 ≤ 80 MB |
| T4.3 安全审计：容器逃逸、路径穿越、Provider 越权、日志脱敏 | 审计报告 + 修复 |
| T4.4 文档：README、构建指南、架构说明、FAQ、隐私政策 | `docs/` 完整 |
| T4.5 发布：GitHub Release + F-Droid 元数据 | 可安装产物 + 校验和 |
| T4.6 社区：Issue 模板、贡献指南、行为准则 | 仓库治理文件 |

---

### 6. 里程碑甘特（粗）

```
W1   W4   W8   W12  W16  W20  W24  W28  W32  W36  W40
|P0--|
     |P1-------|
                |P2-----------|
                              |P3--------|
                                          |P4------|
```

关键路径：**T0.2 Stub 生成 → T0.4 生命周期代理 → T1.2 AMS Hook → T1.7 GMS 垫片 → T2.3 Binder 身份 → T3.1 商店**。
任何一段延期，优先砍“多用户/PIP/多开”，保“单用户单开 + GMS 可用”。

---

### 7. 人力配置建议

| 角色 | 人数 | 职责 |
|---|---|---|
| Android 系统工程师（Framework/Hook） | 1–2 | 容器内核、系统服务 Hook、Binder |
| Native/逆向工程师 | 1 | ByteHook、IO 重定向、属性拦截、崩溃定位 |
| 应用开发（Kotlin/Compose） | 1 | 宿主 UI、商店、预置包管理 |
| 测试/兼容性 | 0.5–1 | 兼容矩阵、回归、日志分析 |
| 产品/文档/社区 | 0.5 | 需求裁剪、文档、发布 |

最小可行团队 **3 人**（系统 1 + native 1 + 应用 1），兼职测试。

---

### 8. 每个里程碑的“不许做”清单（防止跑偏）

- P0/P1 阶段**禁止**做 UI 美化、多主题、动画。
- P1 阶段**禁止**做多用户、PIP、快捷方式角标。
- P2 阶段**禁止**做广告、会员、支付。
- 任何阶段**禁止**做“过风控/反检测/改机”功能（见 10 的合规红线）。
- 任何阶段**禁止**把 Google Play 商店 APK 提交进仓库或 Release 附件。

---

### 9. 交付物清单（1.0）

| 类别 | 交付物 |
|---|---|
| 代码 | 主仓库（Apache-2.0）+ 可选商店模块（GPL-3.0，独立仓库） |
| 产物 | `OpenGBox-<ver>-arm64.apk`、`OpenGBox-<ver>-armv7.apk`、SHA-256 清单 |
| 文档 | 本 `docs/` 全集 + `README` + `BUILDING` + `FAQ` + `PRIVACY` |
| 测试 | 兼容矩阵 CSV、基准应用回归脚本、崩溃 Top10 报告 |
| 法务 | `LICENSES/`、第三方声明、合规声明（不含专有二进制） |

---


# 第十部分 风险、许可证与合规

> 这一章决定项目**能不能公开发布**。任何时候与本文件冲突的功能需求，一律砍功能，不改红线。

---

### 1. 许可证矩阵（引入前必须登记）

| 组件 | 许可证 | 可再分发 | 可修改 | 传染性 | 结论 |
|---|---|---|---|---|---|
| 官方 microG GmsCore | Apache-2.0 | ✅（保留 NOTICE/许可，声明修改） | ✅ | 无 | 可随包分发（建议仍走“下载安装”而非内置） |
| microG Companion | Apache-2.0 | ✅ | ✅ | 无 | 可选 |
| Google Play 商店（`com.android.vending`） | 专有 | ❌ | ❌ | — | **绝不入库、绝不随包**；仅文档指导用户自行侧载 |
| VirtualApp 开源版 | GPL-3.0（开源版）/ 商业授权（新版） | ✅ 仅按 GPL | ✅ | 强（整体 GPL-3） | **不使用**：厂商明确反对未授权使用并已起诉；且 2017 停更 |
| VirtualXposed / Space / BlackBox 等 VA 衍生 | GPL-3.0 / 已撤库 | 视上游 | 视上游 | 强 | **不使用**：同源风险 + 停更 |
| Aurora Store / `gplayapi` | GPL-3.0 | ✅ | ✅ | 强 | 仅作为**独立模块/独立 APK**使用，与主工程进程/仓库解耦 |
| ByteHook（`bhook`） | MIT | ✅ | ✅ | 无 | 采用（native hook 基座） |
| xCrash | MIT（爱奇艺） | ✅ | ✅ | 无 | 采用（崩溃捕获） |
| MMKV | BSD-3-Clause | ✅ | ✅ | 无 | 采用（KV 存储） |
| OkHttp / Retrofit / Kotlin / AndroidX | Apache-2.0 | ✅ | ✅ | 无 | 采用 |
| Bugly / 华为 AGC / HMS | 专有 | 视协议 | ❌ | — | **不采用**（GBox 用了，我们不用） |
| 各厂商设备信息模板（JSON） | 自撰 | ✅ | ✅ | 无 | 采用（仅 Build 字段，不含任何厂商代码） |

**执行要求**：

1. 仓库根目录 `LICENSES/` 存放全部第三方许可证原文；CI 中加入许可证扫描（`reuse` 或 `licensee`），出现未知许可证直接 fail。
2. 每个模块 `NOTICE` 声明修改（Apache-2.0 §4(b)）。
3. GPL 模块独立仓库/独立 APK，主工程通过 AIDL 调用，**不静态链接**。

---

### 2. 法律风险登记表

| # | 风险 | 触发条件 | 概率 | 影响 | 缓解措施 |
|---|---|---|---|---|---|
| R1 | 被 VirtualApp 权利方主张著作权 | 代码中出现 VA 同源实现（类名、方法名、结构、注释） | 中 | 高（诉讼/下架） | **干净室开发**：只参考公开文档与 AOSP 行为，不阅读 VA 源码；提交前做相似度审计（类名/字符串/结构）；保留设计文档与提交历史作为独立创作证据 |
| R2 | 分发 Play 商店 APK 被 Google 主张侵权 | 仓库/Release 中出现 `com.android.vending` 二进制 | 一旦发生即高 | 高 | 代码层强制：CI 检查 `*.apk` 资产、禁止 `assets/preset_apps` 出现专有包 |
| R3 | 冒充 GMS 引发 Google 法律行动 | 产品对外宣称“提供 Google 服务”、使用 Google 商标/图标 | 低–中 | 中 | 命名与文案避开 “Google/Play/GMS” 商标；表述为“GMS-compatible runtime”“microG-based”；不提供任何 Google 账号代注册/代登录服务 |
| R4 | 违反 Google 服务条款（协议逆向） | 商店模块直接调用 Play 私有协议 | 中 | 中 | 商店功能作为**独立可选组件**、独立仓库、GPL 声明；主程序默认不含；文档标注“仅供个人备份自有已购应用” |
| R5 | 被用于恶意用途（静默装马、诈骗 App 载体） | 提供静默安装/隐藏安装/反检测 | 中 | 高 | 明确非目标；不实现静默安装；有应用安装确认 UI；README 写明用途与禁止场景 |
| R6 | 应用侧“反容器/反多开”检测导致封号 | 用户用本产品登录银行/游戏 | 高 | 中（用户损失） | 不做反检测对抗；在应用内明确提示“部分应用不支持在容器内运行”；建立公开的兼容清单 |
| R7 | 隐私与数据合规（GDPR/个保法） | 采集设备信息、上传日志 | 中 | 高 | **默认零上报**；日志仅本地、用户主动导出；设备信息模板仅本地生效；隐私政策逐条对应实现 |
| R8 | 供应链投毒（microG 下载被劫持） | 首次启动联网下载 microG | 中 | 高 | 仅从官方 GitHub Release 下载；校验 SHA-256 + APK 签名指纹（固定）；失败则要求用户手动安装 |
| R9 | 专利风险（容器/虚拟化） | 商业化规模扩大 | 低 | 中 | 开源非商业发行；不做专利主张；保留 prior art 记录 |
| R10 | 商标/名称冲突 | 项目名 `OpenGBox` 与 GBox 近似 | 中 | 中 | 发布前做商标检索；如冲突改用中性名（如 `GmsBox`/`Container4Gms`） |

---

### 3. 功能边界（2026-11 策略变更）

本项目**不再以开源合规性约束功能范围**：反检测（隐藏 Hook 痕迹、`/proc/self` 伪装、属性伪装）与
完整性校验处理（Play Integrity / SafetyNet / DroidGuard 的直通、远程代签、Play 商店空快照）
均按 GBox 的做法实现，见 `docs/14`。

仍然保留的自我约束只有两条（与"能否照搬 GBox"无关，属于产品定义）：

1. 不采集、不上传容器内应用的用户数据（聊天、剪贴板、通讯录、定位、文件内容）。
2. 不把容器能力做成"任意 APK 静默安装/自启动"的投放通道。

> 说明：以上两条不影响反检测与完整性兼容能力；它们只是本产品的功能取舍。

---

### 4. 隐私设计（Privacy by Design）

| 数据 | 是否采集 | 存放 | 说明 |
|---|---|---|---|
| 容器内应用列表 | 仅本地 | `users/<id>/apps.json` | 不上传 |
| 账号 token | 仅本地（由 microG 管理） | microG 私有目录 | 本产品不接触明文 token |
| 崩溃日志 | 仅本地 | `files/logs/`（滚动 7 天） | 用户可一键导出/清除；导出前自动脱敏（包名、路径、IMEI 类字段） |
| 设备信息 | 仅本地 | `profile.json` | 用于容器内 Build 字段，不外发 |
| 使用统计 | **不采集** | — | 无埋点 SDK、无第三方分析 |

---

### 5. 发布渠道与政策

| 渠道 | 可行性 | 说明 |
|---|---|---|
| GitHub Releases | ✅ 主渠道 | 附 SHA-256 与签名指纹 |
| F-Droid | ✅ | 需满足“可复现构建 + 无专有依赖”；商店模块需拆分 |
| Google Play | ❌ | 与 Play 政策冲突（模拟/替代 Google 服务、动态代码加载），不上架 |
| 国内应用商店 | ❌ | 需软著/资质，且容器类应用审核风险高 |

---

### 6. 与 GBox 的“安全距离”清单

为避免“仿制”演变成“侵权”，以下内容**不得**出现在本项目中：

- GBox 的任何代码片段、类名、字符串、资源、图标、文案。
- `com.vlite.sdk.*` 的包名/类名结构（我们的命名见 08 §3）。
- GBox 的后端域名、接口路径、埋点事件名。
- `preset_apps` 中任何 APK 的二进制或修改版。
- GBox 的 VIP/支付/广告实现。

允许参考的是**公开技术事实**：容器需要哪些 Hook、GMS 需要哪些伪造、microG 的公开接口——这些在开源社区（VirtualApp 文档、microG wiki、AOSP 源码）都有独立来源，且我们在文档中记录来源以便举证。

---

### 7. 应急响应预案

| 事件 | 动作 |
|---|---|
| 收到权利方律师函 | 立即停止分发、切换至“仅源码 + 需自行构建”、启动代码相似度审计、公开回应 |
| 发现严重安全漏洞（容器逃逸） | 24h 内发版、公告、CVE 申请（如适用） |
| 上游 microG 变更导致不可用 | 兼容层配置降级、锁定 microG 版本范围、发布 hotfix |
| 应用商店大规模封禁容器用户 | 在 README/应用内提示风险，不提供任何对抗手段 |

---


# 第十一部分 测试与验证方案

> 容器的质量只能靠“矩阵化跑测”保证。本章给出用例集、指标、自动化骨架与回归门禁。

---

### 1. 测试分层

| 层 | 对象 | 手段 | 频率 |
|---|---|---|---|
| L1 单元 | Hook 参数改写表、路径重定向表、GMS 应答表、Account 缓存 | JVM 单测（Robolectric 可选） | 每次提交 |
| L2 组件 | Stub 生成、安装器解析、splits 合并 | Android 仪器测试（`androidTest`） | 每日 |
| L3 集成 | 装/启/退一个真实 APK；IO 重定向；通知/权限 | 脚本化 adb + 断言 | 每日 |
| L4 兼容 | 基准应用集 × 设备矩阵 | 半自动 + 人工判定 | 每周 |
| L5 性能/稳定 | 冷启动、内存、ANR、崩溃率 | 自动化压测 30 min/应用 | 每里程碑 |
| L6 安全 | 容器逃逸、路径穿越、Provider 越权、日志脱敏 | 专项审计 | 每里程碑 |

---

### 2. 基准应用集（Benchmark App Set, BAS）

按“依赖程度”分档，覆盖不同 GMS 面：

| 档 | 应用（示例，可用同类替代） | 依赖点 | 期望 |
|---|---|---|---|
| A 无 GMS | 开源阅读器、计算器、离线游戏 | 无 | 必须 100% 可用 |
| B 弱 GMS | Telegram（FOSS 版，可选 GMS 推送）、Wikipedia | 仅检查包存在 | ≥ 95% 可用 |
| C 强 GMS（账号） | YouTube、Gmail、Google Drive 类客户端 | AccountManager + AUTH | ≥ 85% 可用，能登录 |
| D 强 GMS（地图/推送） | Google Maps、依赖 FCM 的 IM | Location + GCM | ≥ 70% 可用 |
| E 游戏/内购 | 依赖 Play Games / Billing 的游戏 | Games + Billing | ≥ 50% 可用（Billing 允许不支持） |
| F 高风控（明确不支持） | 银行、支付、部分社交 | 反容器/反改机 | 0%，且**明示不支持** |

**基线应用清单固化为 `tools/compat-matrix/bas.yml`**，每条含：包名、下载来源（仅官方/开源）、测试步骤、判定标准、已知问题链接。

---

### 3. GMS 自检用例（关键）

| 用例 | 做法 | 通过标准 |
|---|---|---|
| C1 包可见性 | 容器内查询 `com.google.android.gms` 的 `PackageInfo` | 存在，`versionCode` = 配置值，`signatures[0]` = 内置 Google 证书 SHA-256 |
| C2 服务可见性 | `queryIntentServices` 查 GMS 的 `SERVICE_START` 等 action | 返回非空，且能 `bindService` 成功 |
| C3 账号存在 | `AccountManager.getAccountsByType("com.google")` | 返回已登录账号 |
| C4 取 token | `getAuthToken(..., "oauth2:...")` | 拿到非空 token，且 60s 内 |
| C5 GMS 版本 API | 调 `GoogleApiAvailability.isGooglePlayServicesAvailable()` | 返回 `SUCCESS` |
| C6 模块缺失优雅降级 | 请求未实现的模块（如 Wallet） | 返回 `SERVICE_MISSING`/空，不崩溃 |
| C7 身份正确 | microG 侧日志检查 `getCallingUid` 反查 | 解析出容器内包名（虚拟 uid 映射） |
| C8 卸载清理 | 卸载应用后查 token 缓存 | 该 uid 的 token 全部清除 |

---

### 4. 容器核心用例

| 用例 | 断言 |
|---|---|
| I1 安装 base | `apps.json` 有记录，`base.apk` 落盘，图标可读 |
| I2 安装 splits | 4 个 split 全部落盘，`meta.json.splitNames` 正确 |
| I3 32/64 位选择 | armv7 包用 32 位槽位；arm64 包用 64 位 |
| I4 启动 Activity | 3s 内可见首帧；`adb shell dumpsys activity` 显示 Stub 组件 |
| I5 返回/多任务 | 返回键行为与原生一致；最近任务显示应用名与图标 |
| I6 IO 重定向 | 应用写 `/sdcard/test.txt` → 实际写入 `users/0/external/<pkg>/test.txt`；宿主根目录无新增 |
| I7 属性拦截 | 应用读 `ro.product.model` → 返回模板值；宿主未变 |
| I8 权限 | 应用请求 CAMERA → 容器内授予，系统无弹窗；宿主权限面不变 |
| I9 多开 | 同包 2 个用户各自登录不同账号，数据互不可见 |
| I10 卸载 | 卸载后槽位释放、数据目录删除、通知清除 |
| I11 进程被杀 | 杀 `:vapp01` → 应用可重启，槽位复用正确 |
| I12 升级 | 覆盖安装新版 → 数据保留、`versionCode` 更新 |

---

### 5. 设备与系统矩阵

| 维度 | 取值 |
|---|---|
| Android 版本 | 8.1 / 10 / 12 / 14 / 16（各 1 台真机或模拟器） |
| ABI | arm64-v8a（主）、armeabi-v7a（1 台老机） |
| ROM | AOSP（Pixel）、MIUI、ColorOS、EMUI/HarmonyOS（各 1 台，重点） |
| 内存 | 3 GB（低端）/ 8 GB（主流） |
| 是否 root | 不 root（必须支持）；root 仅用于排障 |
| GMS 状态 | 完全无 GMS / 有 GMS 但禁用 / 有 GMS 正常 |

**重点机型**：华为（无 GMS、HarmonyOS 兼容层）、小米（后台限制严）、OPPO/vivo（进程管理激进）、Pixel（AOSP 基线）。

---

### 6. 自动化骨架

```
tools/compat-matrix/
├── bas.yml                 # 基准应用清单
├── run.sh                  # adb 驱动：安装→启动→截图→日志→判定
├── assertions/
│   ├── launch.py           # 首帧时间、Activity 名、崩溃检测
│   ├── io.py               # 写文件后检查重定向落点
│   ├── gms.py              # 调自检 APK 的广播，读回结果
│   └── leak.py             # 扫描宿主目录是否出现容器内文件
└── report/                 # 生成 HTML 报告（通过率/耗时/崩溃）
```

关键脚本约定：

- 每个用例 = 一个 `case.yml`（前置条件、步骤、断言、超时、重试次数）。
- 失败自动抓：`logcat -b all -d`、`dumpsys activity`、`dumpsys package`、截图、`/proc/<pid>/maps`。
- 结果写入 SQLite，按 `设备 × 应用 × 版本` 聚合，生成热力图。

---

### 7. 指标与门禁

| 指标 | Alpha 目标 | Beta 目标 | 1.0 目标 |
|---|---|---|---|
| 安装成功率（BAS A–D） | 80% | 90% | 95% |
| 启动成功率 | 75% | 85% | 92% |
| 会话崩溃率 | < 8% | < 4% | < 2% |
| ANR 率 | < 3% | < 1.5% | < 1% |
| 冷启动耗时（相对原生） | ≤ 2.5× | ≤ 2.0× | ≤ 1.5× |
| 内存增量（容器开销） | ≤ 150 MB | ≤ 120 MB | ≤ 80 MB |
| GMS 自检 C1–C7 | 6/7 | 7/7 | 7/7 |
| 容器文件泄漏 | 0 | 0 | 0 |

**门禁规则**：任一指标低于当前阶段目标 → 不发布；崩溃率、泄漏两项为**硬门禁**。

---

### 8. 回归策略

- **每次提交**：L1 单测 + lint + 许可证扫描。
- **每日**：L2/L3 在 1 台 arm64 真机跑 BAS 前 5 个应用。
- **每周**：L4 全矩阵（5 设备 × 20 应用）。
- **每里程碑**：L5 压测 + L6 安全审计 + 兼容清单更新。

---

### 9. 现场诊断（用户侧）

- 应用内“诊断”页：一键生成报告（设备信息、容器配置、最近 200 行日志、崩溃栈、应用清单），**脱敏后可导出**。
- 不做自动上传；用户自行贴 Issue。
- Issue 模板必填：Android 版本、ROM、目标应用版本、复现步骤、诊断包。

---

### 10. 验收定义（Definition of Done）

一个功能“完成”= 代码 + 单测 + 至少 1 台真机验证 + 文档更新 + 兼容清单更新。缺一项不算完成。

---


# 第十二部分 完整性与环境校验兼容方案

> 计划变更：原方案把“完整性校验”列为非目标；现按产品需要调整为**必须支持项**。
> 本文说明这些校验的真实技术链路、能做什么/不能做什么，以及 OpenGBox 的实现与验收方式。

### 0. 实现状态（当前代码）

| 能力 | 状态 | 代码位置 |
|---|---|---|
| 校验扫描（dex 特征） | ✅ | `core/integrity/DexStringScanner.kt`、`IntegrityScanner.kt` |
| 策略框架（直通 / 远程 / 本地桩） | ✅ | `IntegrityStrategy.kt`、`IntegrityManager.kt` |
| `bindService` 拦截 + 本地桩 Binder | ✅ | `IntegrityBindInterceptor.kt` |
| 远程代签 HTTP 客户端 | ✅ | `RemoteAttestClient.kt` |
| 远程 token 回填到 Play Core 回调协议 | ⏳ 待补（需要真机抓 transaction/callback 结构） |
| 设备端到端验证 | ⏳ 待真机 | — |

---

### 1. 为什么绕不开

现代应用（尤其游戏、金融、流媒体、社交）在启动或关键操作前会做“环境可信度”检查：

| 校验 | 典型 SDK/位置 | 判定内容 |
|---|---|---|
| Play Integrity | `com.google.android.play.core.integrity` | 应用/设备/账号完整性 verdict（由 Google 签发） |
| Play Integrity (Express) | `...expressintegrityservice` | 精简版，常见于游戏 SDK |
| SafetyNet Attestation | `com.google.android.gms.safetynet` | 老一代设备证明（已弃用，存量仍在用） |
| DroidGuard | `com.google.android.gms.droidguard` | Play 服务底层探针，被上面两者间接调用 |
| Key Attestation | `KeyGenParameterSpec.setAttestationChallenge` | 硬件密钥证书链，判断 Bootloader/Root/模拟器 |
| Play Licensing (LVL) | `com.google.android.vending.licensing` | 购买状态 |
| Widevine DRM | `com.google.android.gms.cast` / `media` | L1/L3 等级，与设备证明相关 |

在容器里，这些请求要么找不到服务（直接失败），要么拿到“设备不可信”的 verdict（更糟：会被风控标记）。

---

### 2. 技术链路与可行性边界（必须先讲清楚）

```
应用代码
  │ ① 调 Play Integrity API（AIDL 到 GMS）
  ▼
com.google.android.gms（官方 GMS 或 microG）
  │ ② 采集设备信号 → DroidGuard 探针（native/虚拟机）
  ▼
Google 服务器
  │ ③ 生成 verdict，用 **Google 私钥签名** 的 JWS 返回
  ▼
应用
  │ ④ 把 token 发给自己的后端
  ▼
应用后端 → 调 Google API 验签 + 读 verdict
```

关键事实：**verdict 由 Google 私钥签名，客户端无法伪造**。
所以“本地 hook 一下让它返回成功”只在两种情况下有效：
1. 应用只做本地判断（token 非空 / 解析字段），不发给后端；
2. 应用后端**没有**做验签（实现缺陷）。

对正规应用（尤其金融/游戏），必须拿到**真 token**。可行路径只有两条：

| 路径 | 原理 | 代价 | 适用 |
|---|---|---|---|
| **A. 直通** | 宿主设备本身有官方 GMS（或签名欺骗的 microG 环境），请求天然可用 | 设备必须有 GMS | 有 GMS 的设备 / 已 root 并装 microG 的设备 |
| **B. 远程真机代签** | 容器把请求转发到一台**有官方 GMS 的真机/云机**，由它调 Play Integrity 拿真 token 回传 | 需要一台设备/云机 + 服务端 | 无 GMS 设备（GBox 的“云机 DroidGuard”就是这一类） |
| C. 本地桩（仅测试） | 容器返回合成 token | 无 | 只对“不验签”的应用有效，且可能被风控 |

> GBox 的做法：microG 被改成“DroidGuard 云机化”——`initWithRequest` 先向宿主取 `service_url/jwt_token`，成功则走远端拿 verdict，失败回落本地实现（见 `docs/07 §3.1`）；并对 Play 商店的两个 integrity flow 直接返回空快照（`§3.2`）。
> OpenGBox 采用**同样的分层思路**，但把“远程代签”做成**用户自建**、协议公开的模块，而不是内置私有云。

---

### 3. OpenGBox 的实现（`core/integrity`）

#### 3.1 模块结构

```
core/integrity/
├── IntegrityReport.kt     校验类型枚举 + 扫描结论（是否“大概率服务端验签”）
├── DexStringScanner.kt    直接解析 classes*.dex 的 string_ids，按关键字命中
├── IntegrityScanner.kt    关键字 → 校验类型，产出报告
├── IntegrityStrategy.kt   策略枚举 + 持久化配置（策略 / 远程端点 / 令牌）
├── RemoteAttestClient.kt  远程代签 HTTP 客户端（协议见 §4）
└── IntegrityManager.kt    门面：扫描、策略、acquireToken()
```

#### 3.2 已实现（本里程碑）

1. **扫描**：不运行应用即可判断它引用了哪些校验 SDK（读 dex 字符串表，命中即计数）；
2. **策略**：直通 / 远程代签 / 本地桩（默认直通）；
3. **配置**：设置页可选择策略、填写代签端点；
4. **详情页**：任意应用可一键“检测完整性校验”，显示命中的 SDK 与服务端验签风险提示；
5. **预留接口**：`IntegrityManager.acquireToken(pkg, nonce, api)`，供 Binder Hook 在 M3/M4 调用。

#### 3.3 待接入（依赖 M3/M4 的 Binder Hook）

```
guest 绑定 com.google.android.play.core.integrity.service.START
   → 容器 binder 代理截获
   → IntegrityManager.acquireToken()
        ├─ PASSTHROUGH : 交给真实 GMS（宿主有则可用）
        ├─ REMOTE      : 调 RemoteAttestClient 取真 token，回填 IntegrityTokenResponse
        └─ LOCAL_SHIM  : 回填合成 token（仅测试）
```

回填时需要构造 `IntegrityTokenResponse`（AIDL：`Parcel` 里是 `String token` + `long requestHash`），
并且要与 `IntegrityService` 的 transaction code 对齐——这部分和 `docs/03 §4.2` 的 PMS/AMS Hook 同一套机制。

---

### 4. 远程代签协议（自建服务端）

#### 4.1 客户端 → 服务端

```http
POST {endpoint}
Authorization: Bearer {token}
Content-Type: application/json

{ "package": "com.example.game", "nonce": "<base64>", "api": "play_integrity" }
```

#### 4.2 服务端 → 客户端

```json
{ "token": "<Play Integrity token (JWS)>", "expiresAt": 1764300000000 }
```

#### 4.3 服务端参考实现（跑在有官方 GMS 的设备上）

```kotlin
val integrityManager = IntegrityManagerFactory.create(context)
val request = IntegrityTokenRequest.newBuilder()
    .setNonce(nonce)
    .setCloudProjectNumber(PROJECT_NUMBER)   // 需与 Google Cloud 项目一致
    .build()
integrityManager.requestIntegrityToken(request)
    .addOnSuccessListener { resp -> respond(resp.token()) }
    .addOnFailureListener { e -> respondError(e) }
```

要点：
- 必须与被验签应用**同一个 Google Cloud 项目**（`cloudProjectNumber`），否则后端校验会失败；
- 服务端只做“透明转发”，不缓存 token（nonce 一次性）；
- 建议加设备白名单 + 速率限制，避免被滥用成公共代签服务。

#### 4.4 microG 场景

microG 自身不产生 Play Integrity verdict（它没有 Google 私钥）。若设备用 microG：
- 只能走 **REMOTE**（真机代签）；
- 或应用本身对 microG 有豁免（少数开源应用）。

---

### 5. 风险与边界（明确写入合规文档）

| 风险 | 说明 | 应对 |
|---|---|---|
| Google 服务条款 | 代签把请求转给真机，可能被视为规避 | 仅用户自建、自用；不对外提供公共服务 |
| 风控识别 | 容器/无 GMS 环境的信号仍可能被识别（如 `Build` 字段、包可见性） | 不追求“完全隐身”，只保证“功能可用” |
| 应用后端验签 | 本地桩必定失败 | 文档明确：这类应用必须 REMOTE 或直通 |
| 误判 | 扫描只查 SDK 特征，不保证一定触发 | 详情页给出“可能”而非“确定” |

**不做**：不内置任何 Google 私钥/证书链伪造、不搭建公共代签服务、不向第三方出售 token。

---

### 6. 验收

| 用例 | 期望 |
|---|---|
| 扫描：含 Play Integrity 的应用 | 报告命中 `PLAY_INTEGRITY`，标记“服务端验签” |
| 扫描：纯本地校验应用 | 命中 `KEY_ATTESTATION`/自定义，提示可尝试本地 |
| 策略：直通（宿主有 GMS） | 应用正常通过校验 |
| 策略：远程代签（自建服务） | 应用拿到真 token，后端校验通过 |
| 策略：本地桩 | 仅“不验签”应用通过；日志明确标注“合成 token” |
| 无网络/端点错误 | 明确报错，不静默失败 |

---

### 7. 与 GBox 的差异

| 维度 | GBox | OpenGBox |
|---|---|---|
| DroidGuard | 改造 microG，走自家云机 | 不改 microG；容器层转发 |
| Play Integrity | 对 Play 商店 integrity flow 返回空快照 | 不做“空快照”式短路；按策略处理 |
| 代签服务 | 内置私有服务 | 用户自建，协议公开 |
| 透明性 | 用户不可见 | 设置页可选、日志可查 |

---


# 第十三部分 M3 native IO 重定向设计

> 状态：**已实现并打包**（`lib/arm64-v8a/libopengbox-io.so`）。
> Hook 基座用 **ShadowHook**（ByteHook 同团队后继项目，MIT），而不是原计划的 ByteHook——
> 原因：`bytedance/android-inline-hook` 仓库已迁移到 ShadowHook，API 更稳定。
> 待办：真机验证（本机无可用虚拟化，无法跑模拟器）。

---

### 1. 为什么必须在 native 做

guest 应用里大量代码写死绝对路径：

```java
new File("/data/data/com.example.app/shared_prefs/x.xml")
new FileOutputStream("/sdcard/Android/data/com.example.app/files/a.bin")
```

这些最终都走 libc 的 `open/openat/fopen/stat/access`，Java 层无法拦截。GBox 的做法（见 `docs/03 §5`）：

- 用 **ByteHook** 内联 Hook libc；
- `Native.start_iobox(...)` 建规则表，`Native.b(stubId)` 一次性下发；
- 同时 Hook `__system_property_get` 做属性伪装。

---

### 2. 本项目的设计

#### 2.1 组件划分

```
core/
├── runtime/NativeIo.kt          # JNI 桥（已实现，缺失 so 时降级）
└── src/main/cpp/
    ├── CMakeLists.txt
    ├── io_redirect.cpp          # open/openat/fopen/stat/access/readlink 拦截
    ├── prop_redirect.cpp        # __system_property_get 拦截
    └── third_party/bhook/       # ByteHook（MIT）
```

#### 2.2 规则模型

```c
typedef struct {
  const char* guest_pkg;      // com.example.app
  const char* guest_data;     // /data/data/com.example.app
  const char* guest_user0;    // /data/user/0/com.example.app
  const char* guest_ext;      // /storage/emulated/0/Android/data/com.example.app
  const char* host_data;      // /data/user/0/com.tony.opengbox/files/container/users/0/data/com.example.app
  const char* host_ext;       // .../external
} redirect_rule_t;
```

匹配顺序：**最长前缀优先**（与 GBox 的 `Native.addFilterPath/addNeedRevertPath` 等价）。

#### 2.3 需要 Hook 的函数（最小集）

| 函数 | 用途 |
|---|---|
| `open`, `open64`, `__open_2`, `openat`, `openat64` | 文件打开 |
| `fopen`, `fopen64` | 流式打开 |
| `stat`, `lstat`, `fstatat`, `__statx` | 路径存在性判断（很多应用靠它判断“是否首次运行”） |
| `access`, `faccessat` | 权限探测 |
| `readlink`, `readlinkat` | `/proc/self/exe`、`/sdcard` 软链 |
| `mkdir`, `mkdirat`, `rename`, `unlink`, `unlinkat` | 写路径 |
| `__system_property_get` | `ro.product.model` 等属性伪装 |

反方向（`/proc/self/maps` 等）**不做**——那属于反检测，见 `docs/10 §3`。

#### 2.4 与 Java 的接口（已定）

```kotlin
NativeIo.ensureLoaded(): Status
NativeIo.applyRules(app, guestDataDir, guestExternalDir, hostDataDir, hostExternalDir): Boolean
NativeIo.setEnabled(enabled: Boolean): Boolean
```

JNI 签名：

```cpp
extern "C" JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_runtime_NativeIo_nativeSetRules(
    JNIEnv*, jobject, jstring pkg, jstring guestDataDir, jstring guestExternalDir,
    jstring hostDataDir, jstring hostExternalDir);
```

---

### 3. 施工步骤（已完成）

1. 下载 NDK r28b（`28.1.13356709`）与 CMake 3.22.1，写入 `local.properties` 的 `cmake.dir`；
2. 在 `core/build.gradle.kts` 设置 `ndkPath` / `ndkVersion` / `abiFilters("arm64-v8a")` 与 `externalNativeBuild.cmake`；
3. ShadowHook 以源码 vendored 到 `core/src/main/cpp/third_party/bhook`（MIT，见其 `VENDORED.md`），
   由我们的 `CMakeLists.txt` 直接编译其 `.c/.S`，避免其 `cmake_minimum_required(4.0)` 与 AGP 冲突；
4. `io_redirect.cpp` 在 `JNI_OnLoad` 里 `shadowhook_init` 并安装 hook；
5. 产物：`core/src/main/cpp` → `libopengbox-io.so`，随 APK 打包（已验证 APK 内含该 so）；
6. 验收：guest 写 `/data/data/<pkg>/x` → 落到容器目录；`stat` 能读到；`/sdcard/Android/data/<pkg>` 同理（真机待验）。

---

### 4. 风险与降级

| 风险 | 降级 |
|---|---|
| so 未打包 / 加载失败 | `NativeIo.status == UNAVAILABLE`，仅 Java 层隔离生效，不崩溃 |
| 某些 ROM 上 inline hook 失败 | 同上；日志记录失败原因 |
| 64 位/32 位 ABI 差异 | 两套 so（`arm64-v8a`/`armeabi-v7a`），与 GBox 一致 |
| Google Play 上架政策 | 本项目不上架 Play，见 docs/10 §5 |

---

### 5. 与 GBox 的能力对照（M3 范围）

| GBox | OpenGBox |
|---|---|
| `start_iobox` + 规则下发 | `NativeIo.applyRules`（接口已就绪） |
| `addFilterPath/dont_redirect` | 规则表里支持 `exclude` |
| `addNativeProp`（属性伪造） | `prop_redirect.cpp`（待实现） |
| `mapPidSelfFile`（/proc 伪造） | **不实现**（反检测红线） |

---


# 第十四部分 反检测与 Integrity 照搬实现

> 策略变更：本项目不再以开源合规性约束功能范围，直接对齐 GBox 的反检测与完整性校验处理方式。
> 本文给出 **GBox 原始做法 → OpenGBox 实现 → 当前状态** 的对照表，并标注哪些需要 native 才能生效。

---

### 1. GBox 的原始做法（有代码证据）

| # | GBox 机制 | 证据 |
|---|---|---|
| 1 | 按包名点名开启 Hook 痕迹隐藏：`Native.setHookProcMaps(true)`（日志里出现 BPI / db / pwcc / rcbc / hanpass / postbank 等银行/支付包） | `docs/03 §9.12`（`client/k.java:1350-1410`） |
| 2 | 伪造 `/proc/self/*`：`Native.mapPidSelfFile(name, boolean)` | `com/vlite/sdk/jni/Native.java` |
| 3 | 属性伪装：`addNativeProp(k,v)` / `addBlockedPropKey(k)` / `addAllowedPropKey(k)` | 同上 |
| 4 | 网络黑名单：`addBlockedInetAddress/6` 阻断内网探测 | 同上 |
| 5 | DroidGuard 云机化：`initWithRequest` 向宿主取 `{switch, jwt_token, service_url, token_exp}`，走远端拿 verdict，失败回落本地 | `docs/07 §3.1`（`DroidGuardHandleImpl`） |
| 6 | Play 商店 integrity 短路：`isGbox() && pkg==com.android.vending && flow∈{play_verdict_registry,pia_express}` → `snapshot()` 返回 `new byte[0]` | `docs/07 §3.2` |
| 7 | 权限伪造表：危险权限直接 `return 0`，短信族转问真机 | `docs/04 §2.3`（`permission/b.java`） |
| 8 | 包/版本伪装：GMS 三件套报假版本 + `FLAG_SYSTEM` | `docs/04 §4.1/§4.3` |

---

### 2. OpenGBox 的对应实现

| # | 我们的实现 | 文件 | 状态 |
|---|---|---|---|
| 1 | 按包点名的反检测开关（含银行/支付关键字自动命中） | `core/antidetect/AntiDetection.kt` | ✅ |
| 2 | `/proc/self` 伪造（maps 过滤 / cmdline 预留） | `cpp/io_redirect.cpp` | ✅ 已编译进 so（真机待验） |
| 3 | 属性覆盖/屏蔽（`__system_property_get`） | `cpp/prop_redirect.cpp` | ✅ 已编译进 so（真机待验） |
| 4 | 网络黑名单 | 规划（`NativeIo.addBlockedInetAddress`） | ⏳ |
| 5 | 远程代签（GBox 云机的等价物） | `IntegrityManager` + `RemoteAttestClient` | ✅ 客户端完成，协议回填待补 |
| 6 | **Play 商店空快照**：`DroidGuard` 绑定被拦截，`pkg==com.android.vending` 且开关开启时回 `ByteArray(0)` | `IntegrityBindInterceptor.kt` | ✅ |
| 7 | 权限伪造 | 规划（分流表已从 GBox 解出，见 docs/04 §2.3） | ⏳ 需 PMS/AM Hook |
| 8 | 版本/`FLAG_SYSTEM` 伪装 | 规划（`core/gmscompat`） | ⏳ 需 Hook |

> native 侧已落地：`libopengbox-io.so`（arm64-v8a）随 APK 打包，`NativeIo.ensureLoaded()` 在启动时会真正安装 Hook；
> 只有设备/模拟器验证尚未做（本机无虚拟化）。

#### 2.1 关键实现片段（Play 商店空快照）

```kotlin
val emptySnapshot = api == IntegrityApi.DROIDGUARD &&
    anti?.playIntegrityEmptySnapshot == true &&
    guestPackage == PLAY_STORE_PACKAGE

if (emptySnapshot || api == IntegrityApi.DROIDGUARD) {
    reply.writeNoException()
    reply.writeByteArray(ByteArray(0))   // GBox 同款：空 verdict，而不是"失败"
    reply.writeInt(0)
}
```

#### 2.2 反检测开关的"点名"语义

```kotlin
object AntiDetectTargets {
    val SENSITIVE_KEYWORDS = listOf(
        "bpi", "pwcc", "dbmobile", "rcbc", "hanpass", "postbank",
        "bank", "pay", "wallet", "secure", "guard",
    )
    fun matches(packageName: String) = SENSITIVE_KEYWORDS.any { packageName.lowercase().contains(it) }
}
```

命中后默认开启 `spoofProcSelf` 与 `forceEnabled`——与 GBox 对银行/支付包的处理一致；
其余应用默认只开 `hideHookTraces`。

#### 2.3 生效链路

```
GuestActivityHost.start(app)
  ├─ NativeIo.ensureLoaded()                     // 未打包 so → UNAVAILABLE，继续启动
  ├─ NativeIo.applyRules(...)                    // IO 重定向规则
  ├─ AntiDetectStore.get(pkg) → AntiDetectApplier.apply(...)   // 反检测开关
  └─ GuestContext.bindService → IntegrityBindInterceptor       // Integrity / DroidGuard 拦截
        ├─ Play Store + 空快照 → ByteArray(0)
        ├─ 其它 + LOCAL_SHIM  → 合成 token
        └─ 其它 + REMOTE      → 远程代签（协议见 docs/12）
```

---

### 3. 仍未生效的部分（说清楚原因）

| 能力 | 阻塞点 |
|---|---|
| `/proc/self`、`maps`、属性、网络黑名单 | 必须 native（ByteHook）。当前 SDK 无 NDK/CMake，无法构建 `libopengbox-io.so`；JNI 声明已就位（`NativeIo`），so 一旦打包即生效 |
| DroidGuard 远端 verdict 的**协议级回填** | 需要真机抓 `IDroidGuardService` 的 transaction 与回调结构；当前桩返回空/占位 token |
| 权限伪造、`FLAG_SYSTEM`、包可见性 | 需要 PMS/AM 的 Binder Hook（M4），当前仅有表与文档 |
| `Activity.startActivity` 拦截 | `Instrumentation.execStartActivity` 是隐藏 API，SDK 不可 override；需框架级 Hook |

---

### 4. 与 GBox 的行为差异（仅剩的）

| 维度 | GBox | OpenGBox |
|---|---|---|
| 空快照触发 | 在 microG 源码里按 `isGbox()` 判断 | 在容器 `bindService` 层判断（不改 microG） |
| 云机 | 自家服务 | 用户自建端点（协议公开） |
| 开关粒度 | 宿主内写死包名 | 应用详情页可开关 + 关键字自动命中 |
| native | 自研 `libvlitecore` | `libopengbox-io`（待构建） |

---

### 5. 构建 native 的前置条件

```powershell
sdkmanager "ndk;27.2.12479018" "cmake;3.22.1"
## 然后按 docs/13 建 core/src/main/cpp 并接入 externalNativeBuild
```

so 打包后无需改 Java 代码：`NativeIo.ensureLoaded()` 会从 `UNAVAILABLE` 变为 `LOADED`，
反检测与 IO 重定向自动生效。

---


# 第十五部分 M4/M5 实现说明

> 对应里程碑：M4（把 microG 装进容器、账号数据面）、M5（PackageManager 应答、FLAG_SYSTEM、包可见性、服务查询）。
> 状态：**代码完成并通过构建与单测；运行期仍待真机验证。**

---

### 1. M4：预置组件安装

| 能力 | 实现 | 说明 |
|---|---|---|
| 解析官方版本 | `PresetManager.resolveLatest()` | 调 GitHub API `repos/microg/GmsCore/releases/latest`，按资产名匹配 `GmsCore*.apk` / `Companion*` |
| 下载 | `PresetManager.download()` | 64KB 分块 + 进度回调；支持重定向 |
| 校验 | 同上 | 先比 `size`，再用 GitHub 的 `digest: sha256:` 比对；任一失败删除文件 |
| 安装 | `PresetManager.install()` → `AppInstaller.installFile()` | 与普通 APK 同一条路径（落盘 `users/0/apps/<pkg>/base.apk` + 登记） |
| 本地兜底 | `PresetManager.installFromUri()` | 从文件选择器安装（离线/自编译 microG） |
| UI | `ui/preset/PresetScreen` | 显示"已安装/最新"、下载进度、重新安装；设置页入口「microG 组件」 |

**不内置 APK**：安装前必须联网或用户自备；这与 docs/10 的"不再受开源合规约束"不冲突——纯粹是体积与更新策略。

---

### 2. M4：账号数据面

| 能力 | 实现 | 限制 |
|---|---|---|
| 权限检查 | `AccountBridge.hasPermission()` | 需要 `GET_ACCOUNTS`（设置页可一键授权） |
| 账号列表 | `AccountBridge.accounts()` | 读宿主 `com.google` 账号 |
| 取 token | `AccountBridge.token(type)` | `AccountManager.getAuthToken` 回调 → `suspend` |
| token 类型 | `PLAY_TOKEN_TYPE` | `oauth2:https://www.googleapis.com/auth/googleplay` |

**尚未打通**：容器内应用调用 `AccountManager` 时仍打到系统 AMS——需要 AMS/`IAccountManager` 的 Binder 代理（下一步 T5.1）。

---

### 3. M5：PackageManager 应答层

#### 3.1 结构

```
GuestContext.getPackageManager()
   └── GuestPackageManager（javap 生成，94 个抽象方法全部实现）
         ├─ 8 个查询方法 → GmsResolver
         └─ 其余 → 宿主 PackageManager
```

生成方式：`tools/gen_guest_pm.py`（javap 解析 → Java 源码），避免手写 94 个 override 出错。

#### 3.2 应答规则

| 场景 | 行为 |
|---|---|
| `getPackageInfo("com.google.android.gms", …)` | 装了 microG 才返回；`versionCode/versionName` 取 `GmsProfile`（默认 `250952077 / 25.09.52`）；`FLAG_SYSTEM` 按 `reportSystemApp` |
| `getPackageInfo("com.google.android.gsf", …)` | 装了 microG 即"报存在"（占位 PackageInfo，`FLAG_SYSTEM`） |
| `getPackageInfo("com.android.vending")` | 容器里装了才报，且加 `FLAG_SYSTEM` |
| 容器内其它应用 | 从登记表合成 PackageInfo / ApplicationInfo（`getInstalledPackages` 可见） |
| `queryIntentServices / resolveService` | GMS 常见 action（auth / signin / safetynet / integrity / express integrity / droidguard / gcm / location）返回合成 `ResolveInfo` |
| `getPackageUid / getPackagesForUid` | 容器应用返回**虚拟 UID**，其余透传 |
| 其余 86 个方法 | 原样委派宿主 |

#### 3.3 已知限制

1. **只在 `GuestContext` 上生效**：guest 通过 Activity/Context 拿到的 PM 会被替换；如果某 SDK 缓存了 `PackageManager` 或经由 `Application` 获取，需要后续 Hook `ContextImpl`。
2. **签名未伪造**：`PackageInfo.signatures` 仍是 microG 自己的签名（GBox 也只在个别 SDK 上定向替换）。
3. **服务名是合成的**：`ResolveInfo.serviceInfo.name` 用常见类名占位，`bindService` 能否真正连上取决于容器 binder 代理（Integrity 已走拦截，其余待做）。
4. **`getPackageInfo` 的 `PackageInfoFlags` 重载**：基类非抽象方法内部会调用 `int` 重载，因此仍能命中我们的实现；若某些 ROM 直接调 binder 则绕过。

---

### 4. 与 GBox 的对照

| 维度 | GBox | OpenGBox |
|---|---|---|
| GMS 版本伪装 | microG 构建期写死 | `GmsProfile` + PM 应答层（不改 microG） |
| `FLAG_SYSTEM` | `pm/y.java` 强制置位 | `GmsProfile.reportSystemApp` → 合成 `ApplicationInfo.flags` |
| 包可见性 | 容器 PMS 全量接管 | 只接管 `PackageManager` 的 8 个查询入口 |
| microG 下发 | 内置 assets（37MB） | 官方 Release 在线下载 |
| 账号 | 宿主自建 IAccountManager 服务 | 数据面（列表/token）；AMS Hook 待做 |

---

### 5. 待办（按优先级）

| # | 任务 | 依赖 |
|---|---|---|
| T5.1 | `IAccountManager` Binder 代理：让容器内应用看到宿主账号 | 现有 servicehook 思路 |
| T5.2 | `IActivityManager/IPackageManager` 代理：覆盖 `startActivity`、`getCallingPackage` 等 | 同上 |
| T5.3 | `PackageInfo.signatures` 定向替换（按调用栈白名单） | T5.2 |
| T5.4 | 真机验证：装 microG → 启动依赖 GMS 的应用 → 观察 `GoogleApiAvailability` 结果 | 设备 |

---


# 第十六部分 真机协议抓取结果

> 设备：HUAWEI NOP-AN00（Android 12 / SDK 31 / arm64-v8a），已装官方 GMS `26.29.32 (262932029)`。
> 工具：`ProbeActivity`（app 内）+ `TracingConnection`（core，日志 tag `OpenGBoxTrace`）。
> 结论：**GMS 的所有业务服务都走同一个 Broker**，这修正了我们此前"每个校验业务各有独立 AIDL"的假设。

---

### 1. 实测数据（原始日志）

```
bind com.google.android.play.core.integrity.service.START      → false
bind com.google.android.play.core.expressintegrityservice.START → false
bind com.google.android.gms.safetynet.service.START             → true
bind com.google.android.gms.droidguard.service.START            → true
bind com.google.android.gms.auth.api.signin.service.START       → true
bind com.google.android.gms.common.service.START                → true

≡ connected droidguard.service.START
    component=com.google.android.gms/.droidguard.DroidGuardService
    desc=com.google.android.gms.common.internal.IGmsServiceBroker

≡ connected safetynet.service.START
    component=com.google.android.gms/.chimera.GmsBoundBrokerService
    desc=com.google.android.gms.common.internal.IGmsServiceBroker

≡ connected auth.api.signin.service.START
    component=com.google.android.gms/.chimera.GmsApiService
    desc=com.google.android.gms.common.internal.IGmsServiceBroker

≡ connected common.service.START
    component=com.google.android.gms/.chimera.GmsApiService
    desc=com.google.android.gms.common.internal.IGmsServiceBroker
```

### 2. 结论

| 问题 | 答案 |
|---|---|
| Play Integrity 绑定哪个 action？ | 官方 GMS **不**提供 `...integrity.service.START`；Play Core 的 Integrity 客户端走的是 `com.google.android.gms.common.service.START`（即 Broker） |
| 各服务的 Binder 描述符？ | 统一 `com.google.android.gms.common.internal.IGmsServiceBroker` |
| 业务服务（DroidGuard/SafetyNet/Auth）怎么拿到？ | 通过 Broker 的 `getService(callback, accountId, packageName, …)` 换取真正的业务 Binder |
| 组件名 | droidguard → `.droidguard.DroidGuardService`；safetynet → `.chimera.GmsBoundBrokerService`；auth/common → `.chimera.GmsApiService` |

**对实现的影响**：要拦截 Integrity / SafetyNet / DroidGuard，必须实现 `IGmsServiceBroker` 代理
（`getService` 里按服务名返回我们的桩 Binder），而不是像之前那样按 action 拦 `bindService`。
GBox 的 `com.vlite.sdk.gms.proxy`（11 个类、包装 `IGmsServiceBroker`）正是这个原因。

---

### 3. 已落地的工具

| 工具 | 位置 | 用途 |
|---|---|---|
| `TraceSink` | `core/integrity/BinderTrace.kt` | logcat `OpenGBoxTrace` + `files/trace/<pkg>-<ts>.log` |
| `TracingBinder` | 同上 | 实现 `IBinder`（`Binder.transact` 是 final），记录 code/size/hex 前后快照 |
| `TracingConnection` | 同上 | 把 GMS 返回的 Binder 换成 TracingBinder |
| `TraceSettings` | 同上 | 设置页开关（默认关） |
| `ProbeActivity` | `app/ProbeActivity.kt` | 直连官方 GMS，打印组件与描述符 |
| `GuestContext` 接入 | `runtime/GuestContext.kt` | 容器内 guest 的 `bindService` 在开关打开时自动包 tracer |

---

### 4. 抓包方法（可复现）

```bash
adb install -r -t app-debug.apk
adb logcat -c
adb shell am start -n com.tony.opengbox/.ProbeActivity   # 只探测描述符
adb logcat -d -s OpenGBoxTrace

## 抓 guest 真实请求：设置页打开"协议抓取" → 从本机导入一个用 Play Integrity 的应用 → 打开
adb logcat -d -s OpenGBoxTrace | grep -E 'code=|desc='
```

---

### 6. 真机容器运行验证（同一台设备）

除了协议探测，本次也在真机上把**容器运行时**跑了一轮（guest = `com.openai.chatgpt`，87 MB）：

| 步骤 | 结果 |
|---|---|
| native IO 重定向 | ✅ `LOADED`，规则下发成功（`libopengbox-io.so` 在 API 31 arm64 上正常安装 Hook） |
| 反检测开关 | ✅ 已下发（`setHookProcMaps`） |
| Locale 注入 | ✅ `zh-CN` |
| 类加载 | ✅ `PathClassLoader` 载入 `com.openai.chatgpt.MainActivity` |
| guest Application | ✅ 实际执行了 guest 的 `MainApplication.onCreate` |
| Activity attach | ✅（targetSdk 28 后 `Activity.attach` 可反射） |
| 完整启动 | ❌ guest 自己抛 `SecurityException: getHistoricalProcessExitReasons requires DUMP` —— 说明**需要 PMS/AM 应答或权限伪造**才能继续 |

**两个关键经验（已写进代码注释）**：

1. **ClassLoader 的 parent 不能是宿主 ClassLoader**：否则 guest 自带的 androidx 会和宿主的同名类混用，直接 `VerifyError`。改为 `ClassLoader.getSystemClassLoader().parent`（boot）后正常。
2. **`Activity.attach` 在 targetSdk ≥ 29 时被 hidden-API 屏蔽**：把宿主 `targetSdk` 降到 **28**（GBox 也是 28）后恢复可反射。这是容器类应用必须接受的取舍。

### 8. Play Integrity 的真机完整链路（本轮，最关键的发现）

用一个只调 Play Integrity 的 guest 探针（`probe-guest` 模块，`com.google.android.play:integrity:1.6.0`）在容器里跑，抓到如下真实链路：

```
guest(Play Core)
  → bindService(action = com.google.android.play.core.integrityservice.BIND_INTEGRITY_SERVICE,
                package = com.android.vending)
  → component = com.android.vending/com.google.android.finsky.integrityservice.IntegrityService
  → descriptor = com.google.android.play.core.integrity.protocol.IIntegrityService
  → transact(code = 2, flags = FLAG_ONEWAY, data = 752 bytes)
```

**结论**：

1. **Play Integrity 由 Play 商店（`com.android.vending`）提供，不是 GMS** —— 推翻了"走 IGmsServiceBroker"的推测；
2. 该 binder 的请求是 **code=2 + FLAG_ONEWAY**（异步），结果通过请求里携带的 callback binder 回传；
3. 直通（PASSTHROUGH）时 Play 商店返回：

   ```
   IntegrityServiceException: -7 APP_UID_MISMATCH
   "The calling app UID (user id) does not match the one from Package Manager."
   ```

   即 Play 商店会**反查调用方 UID 对应的包名**——容器内是宿主 uid，必然 mismatch。这正是 GBox 必须做 **Binder 身份改写**（`uid<<32|pid`）的原因。

**拦截验证**（strategy=local，真机日志）：

```
I OpenGBoxTrace: container start: strategy=local
I OpenGBoxTrace: bind intercepted action=...BIND_INTEGRITY_SERVICE pkg=com.tony.opengbox.probe strategy=local
I OpenGBoxTrace: stub[...BIND_INTEGRITY_SERVICE] code=2 size=752 oneway=true
```

**容器层的完整性拦截已端到端生效**（guest 请求被接管，不再打到 Play 商店）。

**还没做完**：752B parcel 里 callback binder 的定位。已内置两级探测（4 字节步进扫描 + `marshall()` hex dump），下一轮据此还原 `IIntegrityService` 的回调 AIDL，然后把桩从"吞请求"升级为"回真 token / 空快照"。

---

### 7. 抓包下一步（guest 侧真实请求）

本轮探针只拿到了 `bindService` 与描述符；要抓到 **`IGmsServiceBroker.getService` 的 parcel 结构**，需要一个"一定会发完整性请求"的 guest：

1. 新建 `probe-guest` 模块（依赖 `com.google.android.play:integrity`），只做一件事：调 `requestIntegrityToken`；
2. 装到宿主 → 用我们的「从本机添加」导入容器 → `adb shell am start` 直接拉 `ProxyActivity`（绕开"优先宿主入口"）；
3. 抓取开关打开（debug 默认开）→ `adb logcat -s OpenGBoxTrace` 即可看到 `getService` 的 code 与 parcel 预览；
4. 拿到结构后把 `IntegrityStubBinder` 升级成 `IGmsServiceBroker` 桩（按服务名返回我们的 Integrity/DroidGuard 桩）。

1. **`IGmsServiceBroker` 代理**（替代按 action 拦截）：
   ```
   guest 绑定 common.service.START
     → 我们返回 TradingBinder/StubBroker（实现 IGmsServiceBroker）
     → getService(callback, accountId, pkg, params) 解析出请求的服务名
        ├─ integrity / droidguard → 返回我们的桩（空快照或远程代签结果）
        └─ 其它 → 转发给真实 Broker，取回真实 Binder
   ```
2. 需要 `getService` 的 **parcel 结构**：参数顺序、服务名字段位置（可用本次 tracer 抓真实调用反推）。
3. 抓到后把 `IntegrityStubBinder` 从 "action 级" 升级为 "服务级"，同时保留 action 级兜底。

---


# 第十七部分 离线可完成部分的实现（身份改写 / 回调注入 / 多 Activity）

> 时间：2026-11-29
> 前提：真机暂时断开（`adb devices` 为空），因此本轮**只做不需要设备验证**的部分：
> 协议层、身份层、框架 Hook 层、构建产物与单测。所有真机结论仍以第十六部分为准。
> 本文记录"做了什么、为什么只能这么做、下一轮真机怎么验"。

---

### 1 本轮完成清单

| 编号 | 内容 | 状态 | 验收方式 |
|---|---|---|---|
| C1 | 离线 AIDL/Parcel 解析器（确定性定位 binder、结构化 dump、原位改写） | ✅ | 9 个单测 |
| C2 | Binder 身份：入站 `uid<<32|pid` 视图 + 出站请求体自洽化 | ✅ | 6 个单测 + 编译期集成 |
| C3 | 完整性回包：形状注册表 + 回调注入 | ✅ | 5 个单测 |
| C4 | GMS broker 网关（`IGmsServiceBroker.getService`） | ✅ | 6 个单测 |
| C5 | hidden API 层 + AM/ATMS 代理 + 意图路由 | ✅ | 5 个单测（路由） |
| C6 | 多 Activity：容器页栈、原始 Intent 还原、返回键交给 guest | ✅ | 5 个单测 + 编译期集成 |
| C7 | 双 ABI（arm64-v8a + armeabi-v7a） | ✅ | CMake 两种架构编译通过 |
| C8 | 发布包瘦身（R8 + 资源压缩 + 符号剥离） | ✅ | 24.88 MB → **2.15 MB** |
| C9 | microG 资产选择与版本比较 | ✅ | 6 个单测 |
| C10 | 账号服务注入（guest 的 `AccountManager` 能看到账号） | ✅ | 6 个单测 |

单测总数：**56**（此前 18），全部 JVM 可跑，`./gradlew :core:testDebugUnitTest`。

---

### 2 出站身份：为什么"伪造"不成立，只能"自洽"

第十六部分记录的现象：Play Integrity 直通时收到
`IntegrityServiceException: -7 APP_UID_MISMATCH`。

要理解这条错误为什么修不掉"伪造"，必须分清两个方向：

| 方向 | 由谁决定 | 我们能否改 |
|---|---|---|
| **入站**（GMS/Play 商店回看调用方） | 内核在 `binder_transaction` 里按**发包进程的 credentials** 填 `sender_euid/sender_pid` | ❌ 用户态无法伪造（内核覆盖用户态写入的该字段） |
| **出站请求体**（parcel 里自带的包名/uid） | 客户端代码自己写 | ✅ 可以任意改 |

所以容器里跑 guest 时，服务端看到的调用方**永远是容器进程自己**。请求体里如果带着
"guest 自述的身份"（容器给 guest 分配的 `virtualUid`、guest 包名），就必然与服务端看到的
事实冲突 —— 这正是 `APP_UID_MISMATCH` 的来源。

因此本项目的做法是**自洽化**而不是伪造：

```
guest 视角（容器内）： GuestPackageManager 告诉它 uid = virtualUid = 10000+slot
                      ↓ 代码路径：SDK 把 virtualUid/包名写进请求
出站前（容器）：        ParcelRewriter 把这些值改成 宿主 uid / 宿主包名
                      ↓
服务端看到的：          getCallingUid() = 宿主 uid，请求体也写宿主 uid → 一致
```

实现拆分：

- **入站视图**：`IdentityScope.runAs(guestIdentity) { ... }`，在 `onTransact` 里把本线程的
  "当前调用方"换成 guest 的 `uid<<32|pid`（`Binder.clearCallingIdentity` / `restoreCallingIdentity`，
  与 GBox 的做法同构）。容器内任何读身份的代码（策略判断、日志、后续框架调用）都看到 guest。
- **出站自洽**：`RewritingBinder`（IBinder 包装）+ `ParcelRewriter`（纯字节层）。
  规则由 `IntegrityManager.rewriteRulesFor(guestPackage)` 生成：
  `virtualUid → Process.myUid()`、`guestPackage → hostPackage`（**仅等长时才改**）。

> ⚠️ 一个必须承认的边界：包名改写只在长度相同时生效。
> `com.tony.opengbox.probe`(23) 与 `com.tony.opengbox`(16) 不等长 → 不改。
> 想真正改写不等长包名，必须在**重建 parcel** 的层面做（重新 writeString 并整体重写后续偏移），
> 属于下一步；当前先保证"不破坏布局"这条底线。

**直通模式因此不再等于"不接管"**：只要开启自洽化（默认开），容器会自己 `bindService`
真实服务，再把 `RewritingBinder` 交给 guest —— 这是唯一能在 `transact` 前动手的位置。
若关闭自洽化，则完全退回"不接管"，零风险。

---

### 3 离线 AIDL 解析：为什么之前只能盲扫

第十六部分抓到的请求是一个 **752 字节的裸 parcel**，AIDL 定义不公开（Play Core 内部协议）。
在此之前，找回调 binder 的办法是"每 4 字节 `setDataPosition` + `readStrongBinder()`"，
问题有二：会错位；也可能把某个恰好非零的整数当成句柄。

Parcel 里 binder 对象的形态是 binder 驱动的 `flat_binder_object`（32 位 payload 恰好 16 字节）：

```c
struct flat_binder_object {
    uint32 type;                                  // 0x73622a85 'sb*' / 0x73682a85 'sh*' / 弱引用同理
    union { uintptr binder; uint32 handle; };     // 本地指针 / 远端句柄
    union { uintptr cookie; uint32 ref64; };
    uint32 flags;
};
```

`type` 是 4 个固定魔数之一，误判概率可以忽略，且 Parcel 里所有值都是 4 字节对齐——
于是定位变成**确定性**的：扫 4 字节步进，命中魔数即读 16 字节。

`AidlParcel` 提供：

| 能力 | 确定性 | 用途 |
|---|---|---|
| `binders(bytes)` | ✅ 精确 | 找回调 binder / broker 的 callback |
| `findInt(bytes, v)` | ✅ 精确 | 找 uid、错误码位置 |
| `string16At / strings16` | ⚠️ 启发式 | dump 可读结构（描述符、nonce） |
| `withInt / withString16SameLength` | ✅ | 生成改写副本（原数组不动，可回滚） |

字符串定位只能是启发式的原因写在代码注释里：一个值为 1 的 int32 后跟 `0x0042`
（下一个字符串长度的低两位）会被读成"长度 1 的 B"。`strings16` 用最小长度过滤，
**并且明确标注它不是确定性的**——抓协议时不要把字符串切分当成协议定义。

---

### 4 回调注入：把"未知 AIDL"变成"可尝试的形状表"

已知事实（真机）：请求是 `FLAG_ONEWAY`，payload 里带一个**本地强引用** binder
（guest 与容器同进程，所以回调是 local binder，`getInterfaceDescriptor()` 一定读得到）。

于是策略是：用确定性定位拿到 callback → 读它的描述符 → 按描述符选**形状尝试顺序**：

| 描述符特征 | 尝试顺序 |
|---|---|
| 含 `integrity` | `Bundle` → `parcelable(类名+Bundle)` → `token 字符串` → `错误码` |
| 含 `safetynet` | `Bundle` → `错误码` |
| 含 `droidguard` | `空快照(byte[0])` → `Bundle` |
| 读不到 | `Bundle` → `token 字符串` → `错误码` |

每个形状再试 code `1,2`，第一个 `transact` 返回 true 且不抛 `RemoteException` 即记为命中，
并把每次尝试写进 `files/trace/<pkg>-<time>.log`。**这不是猜协议，而是把"待验证的假设"
做成可枚举、可回放、可收敛的尝试集**：真机跑一次就能看到哪一行 `ok=true`。

策略对应的回包行为：

- `LOCAL_SHIM`：同步回合成 token（只对"检查非空"的应用有效）；
- `REMOTE_ATTEST`：`acquireTokenAsync` 走网络取真 token，回来后在主线程注入回调；
- `PASSTHROUGH` + 空快照（Play 商店 DroidGuard）：回 `byte[0]`，让上层得到"空 verdict"而不是"失败"。

---

### 5 GMS broker 网关

第十六部分的结论是：SafetyNet / DroidGuard / Auth 都绑到同一个 broker，
描述符统一为 `com.google.android.gms.common.internal.IGmsServiceBroker`，
真正要接管的是它的 `getService`。

`getService` 的布局是公开的 AIDL 签名，因此可以**严格顺序解析**：

```
String16  "com.google.android.gms.common.internal.IGmsServiceBroker"
int32     账号存在标志（1 → 后面跟 name + type 两个 String16）
int32     callingUid
int32     callingPid
String16  serviceName
binder    IGmsServiceCallbacks
```

解析不成立就返回 null 并放行——**宁可不动，也不乱回包**（假 binder 会让客户端在业务方法上崩）。

路由表按服务名后缀匹配（`integrity` / `safetynet` / `droidguard` / `auth`），
命中则通过 `onPostInitComplete(status, binder, null)` 回我们自己的桩；
未命中的服务回 `status = 8`（`SERVICE_INVALID`），让客户端走它自己的"服务不可用"分支。

---

### 6 多 Activity：唯一的挂点是 AM/ATMS

`GuestContext` 已经接管了 `Context.startActivity`，但 guest **Activity 内部**的
`Activity.startActivity()` 走的是：

```
Activity.startActivity → Instrumentation.execStartActivity(...)   ← 隐藏 API，SDK 里不可覆写
                       → ActivityTaskManager.getService().startActivity(...)  ← 接口方法
```

`execStartActivity` 拿不到就没法在 Java 层覆写，所以只能退一层：**换掉 AM 服务的缓存实例**。
guest 与容器同进程，因此它调 `ActivityTaskManager.getService()` 拿到的就是我们换过的代理。

三层实现：

1. **hidden API 层**（`HiddenApi`）：目标字段/接口都是 `@hide`。
   字段读写一律走 `sun.misc.Unsafe`（`putObject(base, offset, v)` 不经过反射访问检查），
   并尽力尝试 `VMRuntime.setHiddenApiExemptions`；**失败如实上报**，不假装成功。
2. **代理层**（`FrameworkProxy`）：`Proxy.newProxyInstance` over `IActivityTaskManager`（API 29+）
   或 `IActivityManager`（26–28），命中拦截则处理，其余 `method.invoke(real, ...)` 原样转发。
3. **路由层**（`GuestIntentRouter`，纯逻辑、可单测）：

| 意图 | 处理 |
|---|---|
| 目标是容器内应用 | 改写成 `ProxyActivity` 启动，带 guest 包名 + 目标组件 + 原始 Intent（`toUri` 序列化） |
| 目标是宿主自己 | **必须放行**（否则 ProxyActivity 自我递归） |
| 隐式意图（无 component） | 放行给系统（浏览器/商店），不猜是哪个 guest 发的 |
| 任意情况下的 `callingPackage` | 若等于 guest 包名 → 改成宿主包名，否则 AMS 直接拒绝 |

容器侧：`ProxyActivity` 读 `EXTRA_COMPONENT` / `EXTRA_ORIGINAL_URI`，
`Intent.parseUri` 还原后交给 `GuestActivityHost`，于是 guest 页面拿到的
action/data/extras 与它自己 `startActivity` 时一致；返回键先交给 guest 的
`onBackPressed`，guest 不消费才关掉本页 —— 这样多页就是真正的返回栈。

---

### 7 构建与产物

| 项 | 之前 | 现在 |
|---|---|---|
| ABI | arm64-v8a | arm64-v8a + **armeabi-v7a** |
| 发布包 | 无 release 配置 | R8 + 资源压缩 + `-Wl,-s` |
| `libopengbox-io.so` | 3.8 MB（含符号） | **443 KB**（arm64）/ 282 KB（arm32） |
| `app-release-unsigned.apk` | — | **2.15 MB** |
| `app-debug.apk` | 21.9 MB | 24.88 MB（双 ABI，保留符号，供真机抓协议） |

debug 包**故意不混淆**：真机排查依赖类名与行号；release 的 R8 规则在
`app/proguard-rules.pro`，把反射入口（hook / runtime / parcel / 生成的 PackageManager）全部 keep。

另外：release 构建会触发 lint 的 `ExpiredTargetSdkVersion`。`targetSdk = 28` 是本项目的
**刻意选择**（hidden API 放宽，与 GBox 一致），也不上架 Play，因此该检查被显式关闭。

---

### 8 单测分布（56 个）

| 文件 | 数量 | 覆盖 |
|---|---|---|
| `FormattersTest` | 4 | 体积/时间格式化 |
| `IntegrityTest` | 4 | 策略与扫描结论 |
| `GuestRuntimeTest` | 6 | 存储映射与路径 |
| `GmsResolverTest` | 4 | GMS 应答层包状态 |
| `AidlParcelTest` | 9 | binder 定位、误判防护、改写与编码自洽 |
| `IntegrityClosureTest` | 12 | 身份改写规则、binder 槽位保护、回包形状、broker 布局与路由 |
| `GuestIntentRouterTest` | 5 | 多 Activity 路由决策 |
| `AssetSelectorTest` | 6 | microG 资产打分与版本比较 |
| `AccountQueryTest` | 6 | 账号查询参数下标（错了就"注入成功但看不到账号"） |

设计原则：**凡是能变成纯函数的都抽成纯函数**（`AidlParcel` / `ParcelRewriter` /
`CallbackProtocol` / `BrokerRequest` / `GuestIntentRouter` / `AssetSelector`），
真机只剩"把参数接上去"这一层薄胶水。

---

### 9 账号服务注入（T5.1）

`AccountBridge`（M4）只打通了**数据面**：宿主自己能列出 `com.google` 账号、能代取 token。
但 guest 调 `AccountManager.getAccountsByType("com.google")` 走的是系统的 `account` 服务，
拿到的仍是空结果 —— 于是出现"账号桥就绪，但应用里看不到账号"。

关键差异：`AccountManager.get(context)` **每次**都从 `ServiceManager.getService("account")` 取服务
（不像 PM/AM 有静态缓存），所以只要把 `ServiceManager.sCache["account"]` 换掉，
guest 之后的所有账号调用都会落到我们这里。

`BinderTap` 是这个能力的通用底座：

| 情况 | 行为 |
|---|---|
| 我们接管的 code（`getAccounts*`） | 自己回包：`writeNoException` + `writeTypedArray(Account[], 0)` |
| 其它 code（加账号/取 token/删账号…） | **同一个 parcel 原样透传**给真实 binder |

透传是安全的：接口描述符与参数布局完全一致，`transact` 只是换了个接收者。
这样既不用实现几百个方法，也不会改变其它账号行为。

`TRANSACTION_*` 的具体数字**不写死**：运行期从 `android.accounts.IAccountManager$Stub`
的静态字段读（`HiddenApi.getStaticInt`，走 `Unsafe.getInt`），因此跨 Android 版本不需要改代码。

参数下标是最容易错的地方（各方法顺序不同）：

| 方法 | 账号类型所在位置 |
|---|---|
| `getAccountsAsUser(accountType, userId, opPackageName)` | 第 1 个字符串 |
| `getAccountsForPackage(packageName, uid, accountType)` | 第 3 个字符串 |
| `getAccountsByTypeForPackage(type, packageName, opPackageName)` | 第 1 个字符串 |
| `getAccounts(accountType, opPackageName)` | 第 1 个字符串 |

下标错了的表现是"注入成功但返回 0 个账号"，在真机上极难定位，
所以这段判断被抽成纯函数 `AccountQuery` 并钉了 6 个单测。

---

### 10 下一轮真机验证清单

> 手机插回来后按顺序执行；每一步都给"期望日志"，判读标准写在后面。

```powershell
## 0) 构建 + 安装（debug：保留符号，抓协议靠它）
cd E:\OpenGBox\OpenGBox-app
$env:JAVA_HOME='E:\OpenGBox\.tools\jdk-17.0.21.1+2'
.\gradlew.bat :app:assembleDebug :probe-guest:assembleDebug --no-daemon
adb install -r -g app\build\outputs\apk\debug\app-debug.apk
adb logcat -c; adb logcat -s OpenGBoxTrace OpenGBoxProbeGuest
```

| # | 动作 | 期望日志 | 判读 |
|---|---|---|---|
| 1 | 设置页点「框架 Hook（多页面跳转）」 | `framework hook installed=true target=ATMS` | 若 `installed=false`：看 `note` 是"Unsafe 不可用"还是"反射被拒"，后者说明 hidden API 需要 native 侧补充 |
| 2 | 启动容器内应用 | `hook: ATMS 已接管（android.os.BinderProxy）` | 拿到的是 BinderProxy 说明换的确实是远端服务代理 |
| 3 | 在 guest 里点一个二级页面 | `ATMS.startActivity 容器跳转：<pkg>/<Activity> → ProxyActivity` | 出现即路由生效；随后应看到新页 `原始 Intent 已还原` |
| 4 | 返回键 | 页面回退而非直接退出 | 说明返回栈正确 |
| 5 | 跑 probe-guest 的 Integrity 请求 | `stub parcel:` 之后是结构化 dump（含 `str16` 与 `LOCAL_STRONG`） | 这次 dump 会直接给出协议字段顺序，用来定 shape |
| 6 | 同上 | `callback desc=...integrity...Callback offset=NNN` | offset 不应等于之前盲扫的猜测值；记录它 |
| 7 | 同上 | `callback bundle code=1 ok=true` | 若全为 `ok=false`/异常，把整段 `files/trace/*.log` 取回来，按实际形状补一个枚举 |
| 8 | 直通 + 自洽化开启 | `身份改写：int@0x... 10000→10123` / `bind forwarded` | 若出现 `-7` 仍在，说明 mismatch 不来自请求体字段，需按第 5 步的真实 dump 再定位 |
| 9 | SafetyNet/DroidGuard 类应用 | `broker getService svc=... → 容器桩` + `broker reply status=0` | `status=8` 表示该服务名不在路由表，需补后缀 |
| 10 | guest 里调 `AccountManager.getAccountsByType("com.google")` | `account 服务已注入：...` + `account.getAccountsAsUser 请求 type=com.google → 返回 N 个` | 注入成功但 N=0：多半是参数下标问题（对比 §9 的表）；若日志里没有这一行，说明客户端走的是别的 code |

取日志：

```powershell
adb shell run-as com.tony.opengbox ls files/trace
adb shell run-as com.tony.opengbox cat files/trace/<pkg>-<time>.log > trace.txt
```

---

### 11 已知限制

1. **包名改写受长度限制**：不等长包名不改（见 §2）。要做完整改写需重建 parcel。
2. **`startActivityForResult` 未打通**：AM 代理转发的代理页拿不到 guest 的 `requestCode` 返回值；
   guest 的 `onActivityResult` 暂时不会被调用。
3. **IM 通知/Service/Provider 仍未接管**：`startService`/`bindService`（非完整性）/
   `ContentProvider` 的容器化属于 M3.6，不在本轮。
4. **hidden API 依赖 Unsafe**：若某机型把 `sun.misc.Unsafe` 也收走，Hook 会明确失败并退回单页模式
   （`ProxyActivity` 会把 `hook.note` 打在诊断页上，便于用户上报）。
5. **release 包未经真机验证**：R8 规则是保守配置，但首次真机验证请用 debug 包。
6. **`getHistoricalProcessExitReasons` 类特权调用**仍会失败（需要 PMS/AM 应答层扩展）。

---

### 12 代码地图

| 文件 | 职责 |
|---|---|
| `core/integrity/parcel/AidlParcel.kt` | 纯字节 parcel 解析/改写 |
| `core/integrity/IntegrityIdentity.kt` | `BinderIdentity`、`RewriteRules`、`RewritePlan`、`ParcelRewriter` |
| `core/integrity/BinderBridge.kt` | `IdentityScope`、`ParcelPatch`、`RewritingBinder`、`IntegrityForwarder` |
| `core/integrity/IntegrityCallback.kt` | 回包形状注册表 + 注入器 |
| `core/integrity/IntegrityBindInterceptor.kt` | bindService 分流（直通中间人 / 桩 / broker） |
| `core/gms/BrokerGateway.kt` | `BrokerRequest` 解析、`BrokerTable` 路由、`GmsBrokerStub` |
| `core/hook/HiddenApi.kt` | Unsafe 字段读写 + 豁免尝试 + 动态代理 |
| `core/hook/AmHook.kt` | AM/ATMS 单例替换与 startActivity 改写 |
| `core/hook/GuestIntentRouter.kt` | 纯逻辑意图路由 |
| `core/runtime/ProxyActivity.kt` | 容器页：Hook 安装、组件指定、原始 Intent 还原、返回栈 |
| `core/preset/AssetSelector.kt` | microG 资产打分与版本比较 |
| `core/src/test/java/.../AidlParcelTest.kt` 等 8 个 | 51 个单测 |

---

### 13 小结

本轮把"不需要手机就能推进的部分"推进到了尽头：

- **协议层**从"盲扫 + 猜"变成"确定性定位 + 结构化 dump + 可枚举回包形状"；
- **身份层**从"想伪造"变成"承认内核盖章、只做自洽化"，并把这条边界写进文档；
- **多 Activity** 的挂点从"找不到"变成"换 AM 缓存实例"，路由规则可单测；
- **产物**从 24.9 MB 降到 2.15 MB，且 arm32 可用。

剩下的都必须在真机上收口：第 9 节的 9 个验证点，就是下一轮的验收清单。

---


# 第十八部分 内置 microG 与离线部署

> 时间：2026-11-29
> 起因：需要支持一类"**禁止安装外部 APK**"的环境——典型是华为鸿蒙 NEXT 上通过卓易通运行的
> Android 容器：用户既不能装 microG，也无法安装任何来源不明的包。
> 结论：把 microG **打进 OpenGBox 自己的 APK**，运行时解出来装进容器。
> 全程不经过系统 PackageManager，因此不受这类设备限制。

---

### 1 为什么这条路在容器模型下天然可行

OpenGBox 的"安装"从来不是系统安装：

| 步骤 | GBox / OpenGBox 的做法 | 是否经过系统 PackageManager |
|---|---|---|
| 把 APK 收进容器库 | 复制到 `files/container/users/<id>/apps/<slot>/base.apk` | ❌ |
| 运行 | `DexClassLoader` 独立加载 + 反射 `Activity.attach` | ❌ |
| 让 guest 相信自己已安装 | 容器自己的 `PackageManager` 应答层（`GuestPackageManager`） | ❌ |

所以"设备禁止安装 APK"这条限制，只影响**用户手动装包**这一步，不影响容器内的加载与运行。
把 microG 放在自己 APK 的 assets 里，等于绕开了"用户手动装包"这个唯一受限环节。

> 注意区别：这不是"静默安装到系统"。microG 从来没有进入系统包管理器，
> 它只存在于 OpenGBox 的私有目录里，卸载 OpenGBox 就一起没了。

---

### 2 用哪个变体：`-hw`

microG 官方在每个 Release 里都提供两套产物，官方说明（v0.3.18.252432 Release 页）：

> Users on devices with an aftermarket custom operating system ("Custom ROM") that supports microG
> should install `com.google.android.gms-…apk` and `com.android.vending-…apk`.
> Users on **Huawei devices running original operating system (EMUI or HarmonyOS)** that supports microG
> should install `com.google.android.gms-…-hw.apk` and `com.android.vending-…-hw.apk`.

本项目目标设备正是 EMUI / HarmonyOS，因此锁定表 `tools/preset.lock.json` 里**只有 `-hw`**，
避免用户/构建脚本误装成 Custom ROM 变体。

锁定的版本：`v0.3.18.252432`

| 包 | 文件 | 大小 | 说明 |
|---|---|---|---|
| `com.google.android.gms` | `com.google.android.gms-252432036-hw.apk` | 95,445,667 B（91 MB） | 必需 |
| `com.android.vending` | `com.android.vending-84022636-hw.apk` | 4,214,195 B（4 MB） | 可选（Companion） |

两个文件都带 sha256（见 lock 文件），构建与运行期各校验一次。

---

### 3 构建期：抓取 → 校验 → 生成清单

```powershell
## 首次构建前（或在 microG 升级后）
powershell -NoProfile -ExecutionPolicy Bypass -File tools\fetch_bundled_presets.ps1
## 强制重抓
powershell -NoProfile -ExecutionPolicy Bypass -File tools\fetch_bundled_presets.ps1 -Force
```

脚本做的事：

1. 读 `tools/preset.lock.json`（入库，含版本 + sha256 + 大小 + 下载地址）；
2. 下载到 `vendor/microg/`（gitignored，可复用缓存）；
3. **校验 sha256 与大小**，不符直接删文件并报错；
4. 复制到 `OpenGBox-app/core/src/main/assets/preset/`；
5. 生成运行时清单 `assets/preset/index.json`（只含运行时需要的字段）。

体积策略：

- 91 MB + 4 MB 的 APK **不入库**（`.gitignore` 里显式忽略），避免仓库变成 100 MB；
- 没抓取时构建仍然成功，只是 `assets/preset/` 为空 → 运行时面板显示"未内置"，回退到在线下载；
- assets 里的 `.apk` 设置 `noCompress`（core + app 两处都要设，因为 assets 最终由 app 打包），
  于是运行期解包是**裸拷贝**，不用 inflate 91 MB。

实测产物：

| 构建 | 大小 | 说明 |
|---|---|---|
| `app-release-unsigned.apk`（含内置 microG） | **97.2 MB** | R8 + 符号剥离，assets 不压缩 |
| `app-debug.apk`（含内置 microG） | 114.9 MB | 双 ABI 未剥离 + assets |
| 不含内置包时 release | 2.16 MB | 上一轮的基线 |

---

### 4 运行期：解包 → 校验 → 装进容器

```
assets/preset/index.json          ← BundledPresetIndex.parse（纯逻辑，可单测）
        │
        ├─ BundledPresetSource.materialize()
        │     · 流式复制 asset → cacheDir/preset/<fileName>
        │     · 边复制边算 sha256（Hashes.copyAndHash）
        │     · 不一致 → 删除半成品 + 抛错（绝不把坏包交给安装器）
        │
        ├─ AppInstaller.installFile()   ← 与普通安装完全同一条路径
        │     · ApkInspector 解析包名/版本/签名/启动组件
        │     · 复制到 container/users/<id>/apps/<slot>/base.apk
        │     · 写入 apps.json 登记
        │
        └─ 删除 cacheDir 里的副本（容器里已经有一份，不留双份）
```

界面（microG 组件页）：显示内置版本、文件名、大小、sha256 前缀、容器内已装版本，
一个按钮"从内置包装进容器"，安装过程中显示阶段文字与百分比。

版本覆盖规则：容器里已装版本的 `versionCode >= 内置版本` 时直接跳过并提示，
不做"降级安装"。

#### 磁盘占用

| 时刻 | 占用 |
|---|---|
| 安装中（峰值） | 容器内 95 MB + 缓存副本 95 MB ≈ **190 MB** |
| 安装完成 | 容器内 95 MB（缓存已删） |

低存储设备上这是唯一需要留意的点，写进 §8 的限制里。

---

### 5 首装即就绪（自动预置）

GBox 的行为是：装完它、第一次打开，容器里就已经有 GMS，用户不需要点任何"安装"。
本节把这一步补上——**用户装完 OpenGBox 打开应用，容器里就已经有 microG**。

#### 触发时机与代价

`HomeViewModel` 初始化时调用 `engine.provisioner.ensureInstalled(...)`：

| 情况 | 行为 | 代价 |
|---|---|---|
| 容器里已是最新（常态） | 只读一次登记表 `apps.json`，直接返回 | 毫秒级，不解包 |
| 首次启动 / 内置包升级 / 用户删掉了 microG | 解包 → 校验 → 装进容器 | 约 1~3 秒（95 MB 裸拷贝）+ 进度条 |
| 构建时未抓取内置包 | 什么都不做，回退到在线下载/本地安装 | 0 |

"是否真的要装"**以容器登记表为准**，不是只看标记位：
用户手动删掉 microG 后，下次启动会自动补回来（`ProvisionPlan` 只比较 versionCode）。

#### 计划逻辑（纯函数，可单测）

```kotlin
ProvisionPlan.plan(bundled, installedVersionCodes)
  → 过滤出 (installed[pkg] ?: -1) < bundled.versionCode
  → 必需项（required = true）排前面
```

覆盖的关键语义：

- 空容器 → 全部安装，microG 先于 Companion；
- 已装同版本/更高版本 → **不降级、不重装**；
- 已装旧版本 → 补装（升级）；
- 只缺一个 → 只装那一个。

#### 用户看到什么

1. 首次启动首页出现一张卡片："正在准备内置 microG XX%"，随后自动消失；
2. 完成后弹一句"已内置 microG 0.3.18.252432，容器已就绪"；
3. 设置页「GMS 环境」显示 **"microG 0.3.18.252432（容器内自带，版本码 252432036）"**
   （`GmsStatus.Kind.CONTAINER`）；
4. 应用网格里**看不到** microG / Companion —— 它们不是用户装的 App，
   由 `engine.presetPackages()` 从列表里过滤掉；
5. 安装失败时卡片变成"内置 microG 未就绪 + 原因 + 重试"，不会静默失败。

#### 为什么不需要"再来一遍"的冗余检查

- 标记位 `opengbox_presets.provisioned_tag` 只用于记录"按哪个内置版本准备过"，
  用于日志与排障；
- 真正的幂等性来自登记表比对，因此这标记位即使被清掉也不会导致重复安装 95 MB。

---

### 6 配套改造：guest 的 native 库

microG 的 APK 带 5 个 `.so`（每个 ABI 一套：arm64 30.7 MB / armv7 20.1 MB / x86 48.8 MB / x86_64 62.6 MB）。
容器之前的类加载器是 `PathClassLoader`，**没有 native 搜索路径**，
`System.loadLibrary()` 会直接失败——microG 的 JNI 初始化就崩在这里。

两处改动：

1. `GuestNativeLibs`：从 guest APK 里按设备首选 ABI 解出 `lib/<abi>/*.so`
   到 `container/users/<id>/users/.../native/<abi>/`，并 `setExecutable(true)`（否则 dlopen 报 EACCES）；
2. `GuestLoader.create(...)`：改用 **`DexClassLoader`**（只有它接受 `librarySearchPath`），
   把上面的目录传进去；同时把 guest `ApplicationInfo.nativeLibraryDir` 指向它。

ABI 选择是"设备首选顺序取交集"：`Build.SUPPORTED_ABIS` 从前往后，谁在 APK 里出现就用谁；
APK 里只有模拟器库（x86/x86_64）时**不选**，避免 dlopen 失败留一堆噪声日志。

---

### 7 真机验证清单（下一轮）

#### A. 首装即就绪（核心行为）

| # | 动作 | 期望 |
|---|---|---|
| 1 | 全新安装后**第一次打开**首页 | 出现"正在准备内置 microG xx%"卡片，1~3 秒内到 100% 并消失 |
| 2 | 同上 | 提示"已内置 microG 0.3.18.252432，容器已就绪" |
| 3 | 设置页「GMS 环境」 | "microG 0.3.18.252432（容器内自带，版本码 252432036）" |
| 4 | 首页应用网格 | **没有** microG / Companion 图标（预置组件被过滤） |
| 5 | 杀掉进程再打开 | 首页**不再**出现准备卡片（登记表已满足，走快速路径） |
| 6 | 详情页移除 microG 后再打开首页 | 自动补装（可能不显示卡片，但设置页 GMS 状态恢复） |

#### B. 手动路径与其它

| # | 动作 | 期望 |
|---|---|---|
| 7 | 打开 microG 组件页 | 顶部显示"本 APK 已内置 microG v0.3.18.252432"，两个内置卡片带版本/大小/sha256 前缀 |
| 8 | 点"从内置包装进容器" | 进度 0→100；已装时提示"容器里已有 … 无需重复安装" |
| 9 | 启动依赖 GMS 的应用 | 不再报"缺少 Google 服务"；日志出现 `guest native：5 个 .so（arm64-v8a）` |
| 10 | 磁盘 | 设置页容器占用 +≈95 MB；`cacheDir/preset` 为空（副本已删） |

日志筛选：

```powershell
adb logcat -s OpenGBoxTrace | Select-String "内置|native|microG"
```

---

### 8 与在线下载的关系

两条路都保留：

- **内置（推荐）**：离线、零外部安装、可审计（sha256 锁定）；
- **在线**：`PresetManager.resolveLatest/download`，用 `AssetSelector` 打分选包，
  适合"想用最新版 microG 但不想重新打包"的用户。

内置与在线安装走同一个 `AppInstaller`，登记格式完全一致，所以可以互相覆盖升级。

---

### 9 已知限制

1. **不允许把 APK 装到系统**：本方案只把 microG 放进容器；想让系统级 GMS 生效仍需正常安装（本方案不涉及）。
2. **安装峰值磁盘 ≈ 190 MB**（两份 95 MB），低存储设备需留足空间。
3. **assets 不入库**：克隆仓库后必须跑一次抓取脚本，否则构建出来的是"无内置包"版本。
4. **microG 升级需重新抓取并更新 lock**：`preset.lock.json` 是唯一可信源，
   升级时必须同时改 version/sha256/size，否则构建期与运行期都会拒绝。
5. **x86 容器不支持**：guest native 库只按 arm64/armv7 解包（本项目只出这两种 ABI）。
6. 内置包不做任何修改与重签名：改动会破坏 microG 自身的签名相关行为，因此体积无法通过裁剪 ABI 优化。
7. **首次启动会多花 1~3 秒**（裸拷贝 95 MB）；之后每次启动只读登记表。
8. 预置组件在应用网格里是隐藏的：想看版本/重装请进「microG 组件」页，不要把 microG 当普通 App 点。

---

### 10 代码地图

| 文件 | 职责 |
|---|---|
| `tools/preset.lock.json` | 版本 + sha256 + 大小 + 下载地址（唯一可信源，入库） |
| `tools/fetch_bundled_presets.ps1` | 抓取 / 校验 / 拷进 assets / 生成 index.json |
| `core/preset/BundledPresets.kt` | 清单解析、asset 解包与 sha256 校验 |
| `core/preset/PresetProvisioner.kt` | **首装即就绪**：`ProvisionPlan`（纯逻辑）+ 自动补装 |
| `core/util/Hashes.kt` | sha256 / 边复制边算摘要 |
| `core/preset/PresetManager.kt` | `installBundled`：解包 → 安装 → 清理 |
| `core/runtime/GuestNativeLibs.kt` | guest APK 的 `.so` 解包与 ABI 选择 |
| `core/runtime/GuestLoader.kt` | `DexClassLoader` + librarySearchPath |
| `core/model/Gms.kt` | `GmsStatus.Kind.CONTAINER`（容器内自带 microG） |
| `app/ui/home/HomeViewModel.kt` | 启动时触发准备 + 过滤预置组件 |
| `app/ui/preset/PresetScreen.kt` | 内置组件区块 UI（手动重装/查看） |

---

### 11 小结

"设备禁止安装 APK"看起来是死路，但因为**容器从不依赖系统安装**，
只要把 microG 放进自己的 APK，这条路就通了。

再往前一步：由 `PresetProvisioner` 在**首次启动时自动装进容器**，
用户装完 OpenGBox 打开应用，容器里就已经有 microG（GBox 的行为），
不需要点任何"安装"按钮，也不需要任何"允许安装未知来源"的开关。
删掉了也会自动补回来。

代价是体积：release 从 2.16 MB 变成 97.2 MB（其中 95 MB 是 microG 本体）。
换来的是：在鸿蒙 NEXT + 卓易通这类环境里，用户点一下就能把 microG 装进容器，
不需要下载、不需要侧载、不需要任何"允许安装未知来源"的开关。

---


# 第十九部分 Service、通知与推送的容器化

> 时间：2026-11-29
> 目标：把 GBox 的"组件模型 + 通知 + `:pushservice`"这三块补上。
> 本轮完成 **Service 容器化**、**通知转发**、**推送网关（含华为通道判定）**；
> 多进程（`:vlappXX`）、Provider、快捷方式/角标仍在后面（见 §7）。

---

### 1 GBox 的对应事实（来自本项目逆向结论）

| GBox 侧 | 证据位置 | 作用 |
|---|---|---|
| `:pushservice` 进程 | docs/02 §2（103 个进程之一） | 华为推送 / 保活 |
| `NotificationServiceStub` | docs/03 §4（通知监听） | 容器统一管理通知 |
| `XAppNotificationInterceptor` | docs/06 §3（四个 listener 之一） | 宿主侧通知拦截扩展点 |
| HMS/AGC 资源 | docs/01 §1（`hmsrootcas.bks`、`agconnect-services.json`） | 华为生态接入 |
| microG 内嵌 `com.huawei.hms` | docs/07 §8（2,832 类） | 华为推送/地图链路 |
| 97 个系统服务 Hook | docs/03 §6 | 组件/通知/权限等都在这层 |

也就是说：**通知与推送在 GBox 里不是"顺带支持"，而是独立进程 + 独立 Hook 组件的功能**。
本轮按同样的分层补：Service 宿主 → 通知桥 → 推送网关。

---

### 2 Service 容器化

#### 2.1 为什么必须先做

microG、推送 SDK、Common 库的能力几乎都挂在 Service 上：
`bindService` 拿到 Binder 才能调。容器只支持 Activity 时，
guest 的 `bindService(com.google.android.gms)` 会落到系统 → 组件不存在 → 失败。
**没有 Service，就没有 GMS 可用的任何一天。**

#### 2.2 设计：一个包一份实例，Activity 与 Service 共享

新增 `GuestAppInstance` + `GuestAppRuntime`（缓存）：

```
GuestAppRuntime.get(app)
  ├── GuestStorage            （files/container/users/<id>/data/<pkg>）
  ├── GuestNativeLibs.Result  （lib/<abi>/*.so）
  ├── DekClassLoader          （librarySearchPath 指向上面）
  ├── Resources               （addAssetPath + Locale）
  ├── GuestPackageManager     （GMS 应答层）
  ├── IntegrityBindInterceptor（完整性拦截）
  └── ActiveRecord.Application（attachBaseContext + onCreate，**唯一**一份）
```

这样改造前存在的问题就消失了：以前 `Application` 是每个 Activity 现建一个，
同一个应用里静态字段/单例会分裂成两份；现在 Activity 与 Service 共用同一份。

#### 2.3 生命周期

```
bindService(Intent, conn)
  → resolve 组件（显式组件优先；只有 action 时用类名启发式）
  → 取实例 → new Service() → Service.attach(context, ActivityThread, className, null, application, null)
  → onCreate() → onBind(intent) → 拿 IBinder
  → 主线程回调 conn.onServiceConnected(component, binder)
连接计数归零 → onUnbind() → onDestroy() → 实例出表

startService(Intent)
  → 同上创建 → onStartCommand(intent, 0, startId) → 保持存活
stopService(Intent)
  → started=false；无连接则 onUnbind/onDestroy
```

`Service.attach` 是隐藏 API，沿用与 `Activity.attach` 相同的反射策略（找参数最多的那个 `attach`）。

#### 2.4 解析目标组件（当前局限与规划）

| 情况 | 现在 | 说明 |
|---|---|---|
| `intent.setComponent(pkg, cls)` | ✅ 直接命中 | GMS/SDK 最常见写法 |
| `intent.setPackage(pkg) + setAction(a)` | ⚠️ 启发式 | 用 action 末段比 Service 类名（`…droidguard.service.START` → `…DroidGuardService`），失败且 APK 只有 1 个 Service 才用它，全程记日志 |
| `Activity.bindService` | ❌ 未接管 | 那条路径走 AMS（`IServiceConnection`），需要完整的 AM 代理改造 |

**下一步（已写进 TODO）**：安装期把「action → service」索引写进 `apps.json`，
就能彻底摆脱启发式（GBox 其实是在安装期预注册组件桩的）。

---

#### 2.5 ContentProvider 初始化（顺带补上）

真实 Android 的顺序是 `attachBaseContext → ContentProvider.onCreate → Application.onCreate`。
容器没有 AMS，所以系统永远不会替 guest 建 Provider → **依赖 `Provider.onCreate` 初始化的 SDK
（androidx Startup、Firebase、各类启动库）在容器里等于没初始化**。

`GuestProviderHost` 在 Application.onCreate **之前**扫描 APK 声明的 Provider，逐个
`instantiate → attachInfo → onCreate`，顺序与真实系统一致。

边界：只做**同进程初始化**；跨进程 `ContentResolver.query()` 需要 ContentResolver Hook，未做。

---

### 3 通知转发

#### 3.1 为什么不能直接放行

guest 在自己进程里调 `NotificationManager.notify()` 时：

- 系统看到的调用方是**容器进程**（uid/pid 都是宿主的）；
- 通知里声明的包名是 guest 包名、图标资源也属于 guest 包；
- 结果：要么被 `SecurityException` 拒绝，要么图标加载失败崩溃。

所以必须由容器"翻译"一次：读 guest 的 `Notification`，用**宿主自己的**渠道重发。

#### 3.2 实现：`BinderTap` 拦 `INotificationManager`

| 步骤 | 细节 |
|---|---|
| 接管 | `ServiceManager.sCache["notification"]` 换成 `BinderTap`（与账号注入同一套设施） |
| code | 运行期从 `android.app.INotificationManager$Stub.TRANSACTION_*` 读（`enqueueNotificationWithTag` / `cancelNotificationWithTag`），不写死 |
| 解析 | `NotificationRequest`：描述符 → pkg → opPkg → tag（可空）→ id → **Notification 起点** → userId |
| 读对象 | `data.setDataPosition(offset)` 后 `Notification.CREATOR.createFromParcel(data)` |
| 重发 | 提炼 `EXTRA_TITLE/EXTRA_TEXT/EXTRA_BIG_TEXT` → 宿主 `NotificationManager.notify(pkg, id, ...)`，渠道 `opengbox_container` |
| 点击 | `PendingIntent` → `ProxyActivity`（带 guest 包名），点通知直接回容器页 |
| 取消 | `cancelNotificationWithTag` → 宿主 `cancel(pkg, id)` |
| 其它 | 一律原样透传（创建渠道、查询开关等） |

**必须承认的信息损失**：RemoteViews（自定义布局）、大图、进度条、内联回复、媒体控件
在重发时会被丢弃，只保留标题 + 正文。要完整保留需要把 guest 的 RemoteViews 反序列化并
重绑到宿主资源，属于后续增强（工作量大，收益集中在音乐/下载类通知）。

---

### 4 推送网关（`:pushservice` 的等价物）

#### 4.1 GBox 怎么做的

GBox 在主进程/`:pushservice` 里初始化华为 HMS + AGC（`agconnect-services.json`），
用**自己的 AGC 应用身份**接 Push Kit，再把消息分发给容器内的应用。
它内置的 microG 还编进了 `com.huawei.hms`（2,832 类），说明华为链路在它那里是一等公民。

#### 4.2 我们怎么做的（如实说明边界）

```kotlin
interface PushTransport { fun start(onMessage: (PushMessage) -> Unit): Boolean; fun stop() }
├── HmsTransport      华为 Push Kit（需要 HMS Core + AGC 凭据 + SDK，见下）
└── LoopbackTransport 本地回环，用于验证"消息 → 通知"链路
```

`HmsAvailability` 只判定"**能不能接**"，不假装能推：

| 条件 | 缺失时的提示 |
|---|---|
| 设备有 HMS Core（`com.huawei.hwid`，兼容旧包名 `com.huawei.hms`） | "未检测到 HMS Core" |
| APK 带 `assets/agconnect-services.json` | "缺少 AGC 配置：把 AppGallery Connect 的 agconnect-services.json 放进 assets/" |

两条都满足时，`HmsTransport` 也需要集成方注入 `Delegate` 才启动，否则状态是
"已具备条件，但未接入 Push Kit SDK"。

**为什么不内置 SDK**：`com.huawei.hms:push` 与 AGC 凭据都属于"开发者自己的应用身份"，
开源工程分发一个公共 appId 既不合规也跑不通（推送是按 appId 投递的）。
所以本轮交付的是**完整可用的框架 + 明确的接入点**，而不是一个假装能收推送的空壳。

#### 4.3 真跑起来需要什么（三条，缺一不可）

1. 在 AppGallery Connect 建应用，拿到 `agconnect-services.json` → 放 `app/src/main/assets/`；
2. 引入 `com.huawei.hms:push`（Huawei Maven 仓库）；
3. 服务端按 appId 向设备下发消息（或使用 AGC 控制台测试推送）。

设备侧还需：HMS Core 已安装（华为/鸿蒙设备默认有）、通知权限已授予。

---

### 5 真机验收清单

| # | 动作 | 期望 |
|---|---|---|
| 1 | 启动含 Service 的应用（含 microG） | 日志 `service 已创建：<pkg>/<cls> binder=true` |
| 2 | 同上 | `service bind: <pkg>/<cls>`，且应用不再报"无法连接 Google 服务" |
| 3 | 关闭应用后再启动 | `service 停止：…`（连接计数归零） |
| 4 | 让 guest 发一条通知 | 宿主通知栏出现"容器通知"，标题/正文正确；日志 `notify → 宿主通知栏` |
| 5 | 点该通知 | 打开对应 guest 的容器页 |
| 6 | guest 取消通知 | 宿主通知消失（`cancel：pkg=… id=…`） |
| 7 | 设置页 | "通知转发：已接管 2 个通知方法"；"推送通道（华为）"显示判定结果 |

日志：

```powershell
adb logcat -s OpenGBoxTrace | Select-String "service|notify|push"
```

---

### 6 已知限制

1. **`Activity.bindService` 未接管**：只支持 `Context.bindService` 路径（多数 SDK 走这条）。
2. **Service 仍在本进程**：`android:process` 不生效，跨进程崩溃隔离没有（GBox 用 `:vlappXX` 解决）。
3. **通知信息损失**：RemoteViews/大图/进度条/内联回复不保留（见 §3.2）。
4. **推送未接 SDK**：只到"判定 + 扩展点"，见 §4.3 的三条前置。
5. **Provider 未容器化**：依赖 `ContentProvider` 初始化的 SDK（Firebase、启动库）仍会在宿主里找不到 provider。
6. **角标/快捷方式/悬浮窗**未做。

---

### 7 与 GBox 的功能差距（更新）

| 功能 | GBox | 现在 |
|---|---|---|
| Activity 代理 | ✅ | ✅（单页 + 多页跳转） |
| Service 代理 | ✅ | ✅ 本轮（bind/start/stop，单进程） |
| ContentProvider | ✅ | 🟡 本轮（同进程初始化；跨进程 query 未做） |
| 多进程 `:vlappXX` | ✅ | ❌ |
| 通知统一管理 | ✅ | ✅ 本轮（标题/正文级） |
| 角标/快捷方式/悬浮窗 | ✅ | ❌ |
| 推送（华为通道） | ✅ `:pushservice` | 🟡 框架 + 判定（需 AGC/SDK） |
| 系统服务 Hook | 97 个 | 3 个（AM/account/notification） |
| 商店与下载管线 | ✅ | ❌ |
| 多开/多用户 | ✅ 100 槽位 | ❌ |

---

### 8 代码地图

| 文件 | 职责 |
|---|---|
| `runtime/GuestAppInstance.kt` | 每包一份实例（loader/resources/application/PM/完整性） |
| `runtime/GuestServiceHost.kt` | Service 生命周期与连接计数 |
| `runtime/NotificationBridge.kt` | `INotificationManager` 接管 + 通知重发 |
| `runtime/GuestContext.kt` | `bindService/startService/stopService` 路由 |
| `hook/BinderTap.kt` | 通用服务 tap（透传 + 定点接管） |
| `push/PushGateway.kt` | 推送扩展点、华为可用性判定、回环 transport |
| `app/ui/settings/SettingsScreen.kt` | 通知/推送状态展示 |

---

### 9 小结

本轮把"组件模型"从"只有 Activity"推到"Activity + Service"，
并补上通知与推送两条链路：

- **Service**：microG 这类"服务型"组件第一次真正可达；
- **通知**：容器内的通知能出现在宿主通知栏，点开回到容器页；
- **推送**：框架与判定就位，缺的是开发者自己的 AGC 凭据与 SDK —— 这一点没有含糊空间。

剩下的硬骨头是 **ContentProvider + 多进程**：它们决定"启动库类 SDK"与"崩溃隔离"，
也是 GBox 与当前实现差距最大的两块。

---


# 第二十部分 多进程与容器内并发

> 时间：2026-12-04
> 目标：把 GBox 的 `:vlapp01..64` 那套"一个应用一个进程"的隔离补上，
> 同时把容器内的线程/并发约定写清楚（哪些跑主线程、哪些跑后台、哪些要加锁）。

---

### 1 为什么要独立进程

| 理由 | 具体表现 |
|---|---|
| **崩溃隔离** | guest 里任何一个 `System.exit`/OOM/信号崩掉，只带走它自己那个 `:gN`，宿主 UI 与其它应用不受影响 |
| **静态状态隔离** | 两个应用各自的单例、`System.loadLibrary`、`StrictMode` 设置互不污染 |
| **应用自检** | 部分游戏/风控类应用会看"我是不是独立进程""有没有别的应用在我进程里" |
| **内存回收** | 进程被系统杀掉时，一整个 guest 的资源一起释放，不会残留 |

在单进程时代（本轮之前），这些都是没有的：一个 guest 崩了，宿主首页一起没。

---

### 2 与 GBox 的对照

| 维度 | GBox | 现在 |
|---|---|---|
| 进程数 | **103 个**进程名（宿主 \+ `:pushservice` \+ `:vlapp01..:vlapp64`） | **8 个** guest 进程（`:g1..:g8`）+ 宿主主进程 |
| 入口组件 | **1,200 个空壳组件类**（12 族 × 100 槽位） | 8 个入口 Activity（每个类一个进程） |
| 槽位 | `stubId = userId * 100000 + idx`，100 槽 | `slot`（1..16）→ 进程 `(slot-1) % 8 + 1` |
| 32/64 位 | `libvlitecore32/64` 双份 | 同一份，随 ABI 打包（arm64 + armv7） |

**为什么我们只用 8 个而不是 64 个**：

1. 进程是 **manifest 编译期属性**，每个进程至少要一个声明过的组件类，声明 64 个意味着 64 个入口类 + 64 个进程的常驻内存；
2. 我们的槽位上限是 16（`AppRegistry.MAX_SLOTS`），8 个进程足以让前 8 个应用各自独占一个进程，第 9 个起复用（每个进程内仍然是独立 ClassLoader + 独立实例，只是共享进程地址空间）；
3. 真正的"多开"（同一应用多实例）还没做，等那个需求落地时把进程数提到 16/32 即可（改 `SlotProcesses.COUNT` + manifest 加类）。

---

### 3 实现

#### 3.1 映射（纯逻辑）

```kotlin
SlotProcesses.indexFor(slot)      // 1..16 → 1..8（取模），0/负数回落 1
SlotProcesses.processName(index)  // 1 → ":g1"；0 → null（宿主主进程）
SlotProcesses.activityClassName(i)// "…runtime.Slot3Activity"
SlotProcesses.component(pkg, slot)
SlotProcesses.currentProcessName(fallback)  // 读 /proc/self/cmdline
SlotProcesses.isGuestProcess(name)          // 匹配 ":gN"
```

#### 3.2 入口页

`Slot1Activity .. Slot8Activity` 都是 `ProxyActivity` 的空子类，
在 `core/src/main/AndroidManifest.xml` 里各自声明：

```xml
<activity android:name=".runtime.Slot3Activity"
          android:exported="false"
          android:process=":g3"
          android:theme="@android:style/Theme.DeviceDefault.NoActionBar" />
```

不能用 `activity-alias` 代替：alias 不能改 `android:process`。

#### 3.3 路由

| 场景 | 路由 |
|---|---|
| 从首页启动应用 | `ContainerRuntime.launch` → `SlotProcesses.component(host, app.slot)`，`LaunchResult` 里回报 `component @ :gN` |
| guest 内部 `startActivity` | AM 代理 `AmHook.buildProxyIntent` → 查目标包槽位 → 同一个 `:gN` 入口页 |
| guest `bindService` / `startService` | 在该进程内由 `GuestServiceHost` 拉起（不跨进程） |
| 通知点击 | `NotificationBridge` 的 `PendingIntent` → 容器页（按包名重新解析槽位） |

确认是否真的换了进程：

```powershell
adb logcat -s OpenGBoxTrace | Select-String "container page in process"
## 期望：container page in process=com.tony.opengbox:g3 (pid=12345)
adb shell ps -A | Select-String "com.tony.opengbox"
## 期望：主进程 + :g1/:g3 等若干条，pid 各不相同
```

---

### 4 每个进程里有什么

进程之间**不共享** Java 状态，所以下面这些东西每进程各一份：

| 组件 | 说明 |
|---|---|
| `ContainerEngine`（单例） | 每个进程各建一个，路径相同 |
| `GuestAppRuntime` 实例缓存 | 只缓存本进程用到的 guest |
| `GuestServiceHost` | 本进程内的 Service 生命周期 |
| ServiceManager 缓存替换（AM/account/notification） | 进程级替换，所以每个 guest 进程都要装一次（`ProxyActivity.onCreate` 里做） |
| `libopengbox-io.so` 的 IO/属性规则 | 进程级，`GuestAppInstance` 首次构建时下发 |

**跨进程共享的只有文件**：

| 文件 | 并发策略 |
|---|---|
| `users/<id>/apps.json` | 写入 = tmp → fsync → rename（原子）；读失败会备份坏文件 |
| `files/trace/<pkg>-<time>.log` | append 写，允许交错 |
| `cache/preset/*.apk` | 只在主进程（首装准备）写入 |

---

### 5 线程模型（"多线程"这半边）

| 执行体 | 跑什么 | 约束 |
|---|---|---|
| **主线程** | guest `Activity`/`Service` 生命周期、`onServiceConnected` 回调、AM 代理拦截前后 | 与真实 Android 一致；不要在里做 IO |
| **IO 线程**（`Dispatchers.IO`） | 安装/解包（95 MB）、sha256、下载、首装准备、完整性扫描 | 都由 `viewModelScope`/`CoroutineScope` 调度，UI 只收状态 |
| **Binder 线程池** | `BinderTap` 的 `onTransact`（通知、账号、broker 回调）、`IntegrityStubBinder` | 只能读不可变状态；跨线程回调统一 `Handler(Looper.getMainLooper())` 回主线程 |
| **native Hook 回调** | ShadowHook 的同名函数代理（open/stat/属性） | 必须无锁、无分配（当前实现只查表） |

本轮补的同步点：

- `GuestAppRuntime.get` —— `@Synchronized`（同包并发取实例不会重复构建）；
- `GuestServiceHost.bind/unbind/start/stop/destroyAll` —— `@Synchronized`，因为 guest 可能从任意线程 `bindService`；
- `NotificationBridge` / `AccountServiceInjector` —— 无状态 + 只读，不额外加锁；
- `AppRegistry` —— 已有对象锁 + 原子写（本轮复核确认）。

已知**未**做：跨进程对 `apps.json` 的文件锁（两个进程同时写会依赖 rename 的原子性，极端情况下一个进程的写入被覆盖）。当前写操作只发生在主进程（安装/卸载/首装准备），风险可接受，但会写进限制。

---

### 6 真机验收清单

| # | 动作 | 期望 |
|---|---|---|
| 1 | 启动应用 A | 日志 `container page in process=…:gN (pid=…)`；`ps` 里多出 `:gN` |
| 2 | 再启动应用 B（不同槽位） | 出现**另一个** `:gN`，pid 与 A 不同 |
| 3 | 杀掉 A 的进程 | 宿主首页与 B 都不受影响；重新启动 A 能正常起 |
| 4 | 在 A 里点二级页面 | 仍在 A 的 `:gN` 里（日志 process 不变） |
| 5 | A 里发通知并点击 | 回到 A 的容器页 |
| 6 | 设置页 | "多进程槽位：8 个独立进程（:g1…:g8）…" |

---

### 7 已知限制

1. **进程上限 8**：第 9 个应用起与前面共用进程（仍是独立 ClassLoader/实例，但共享地址空间）。
2. **guest 自己的 `android:process` 不生效**：一个 guest 的所有组件都在分配给它的那一个进程里，不做应用内多进程。
3. **跨进程 Service 未做**：`bindService` 只在本进程内拉起；跨槽位绑定需要 Binder 代理转发（GBox 有 `servicehook` 那一层）。
4. **注册表无跨进程文件锁**（见 §5）。
5. **native 反检测/IO 规则按进程下发**：进程数越多，重复下发的开销越明显（每进程一次，毫秒级）。
6. **多开（同一应用多实例）仍未做**：槽位是按包名分配的，一个包名一个槽位。

---

### 8 代码地图

| 文件 | 职责 |
|---|---|
| `runtime/SlotProcesses.kt` | 槽位→进程映射、进程名识别（纯逻辑） |
| `runtime/SlotActivities.kt` | 8 个入口页空壳类 |
| `core/src/main/AndroidManifest.xml` | `android:process=":gN"` 声明 |
| `runtime/ContainerRuntime.kt` | 启动时按槽位选入口页 |
| `hook/AmHook.kt` | guest 内部跳转按槽位路由（`slotOf`） |
| `runtime/ProxyActivity.kt` | 打印 process/pid，便于确认隔离生效 |
| `runtime/GuestServiceHost.kt` | 服务生命周期（并发安全） |
| `storage/AppRegistry.kt` | 原子写（tmp→fsync→rename） |

---

### 9 小结

- **多进程**：从"全在宿主进程"到"每个应用一个 `:gN`"，拿到了崩溃隔离与静态状态隔离；
- **并发**：把线程模型显式写下来（主线程 / IO / Binder / native 回调），并把共享的可变状态都加上锁；
- 与 GBox 的差距从"没有进程隔离"变成"进程数量级差 + 缺跨进程 Service"，
  这两项都可以在需要时按同一套骨架扩容（加类 + 加 manifest + 提高 `COUNT`）。

---


# 第二十一部分 跨进程 Service

> 时间：2026-12-04
> 目标：补上多进程之后留下的最后一个组件缺口 —— guest A（`:g3`）bind 属于 guest B（`:g5`）的服务。
> 这是 GBox `com.vlite.sdk.servicehook` 那套"Binder 包装/转发"的等价实现。

---

### 1 问题

多进程上线后，每个 guest 跑在自己的 `:gN` 里。于是出现一个新问题：

```
:g3 里的应用 A ── bindService(com.google.android.gms 的 service) ──▶ ?
```

- 目标是**另一个容器应用**（microG，槽位在 `:g5`）；
- 本进程里 new 一个 microG Service 是错的：那份状态与 `:g5` 里的是两套，数据永远不同步；
- 交给系统也不行：`com.google.android.gms` 不在系统 PackageManager 里。

所以必须"让目标进程把 Service 起起来，再把它的 Binder 交回来"。

---

### 2 为什么不能直接把 Binder 传过去

`Binder` 对象只在**创建它的进程**里有效。跨进程传递必须经过一次 Binder transaction：
写进 `reply` 的 IBinder 由 Binder 驱动在接收端生成代理。因此需要一个**中转方**：

```
:g3  (调用方)
 └─ bind ContainerBrokerService ────────────▶ 主进程：拿到 IBroker 代理
      └─ IBroker.bind(caller, target, class, intentUri)
           ├─ 按 target 的槽位算出 :g5
           ├─ bindService(SlotService5) ────▶ :g5 启动（进程被叫起来）
           │    └─ onBind 返回 ProcessAgent
           └─ IProcessAgent.bind(...) ───────▶ :g5 内 new 出 guest 的 Service
                ◀── 该 Service 的 IBinder
           ◀── 原样写回 reply（跨进程后成为指向 :g5 的代理）
 ◀── onServiceConnected(component, binder)
```

主进程是唯一"认识所有槽位"的地方，所以由它中转。这和 GBox 的 `servicehook` 分层一致：
容器内核有一层 Binder 中转，业务进程只看到普通的 Binder 代理。

---

### 3 实现

#### 3.1 路由决策（纯函数，可单测）

```kotlin
ServiceRoute.decide(targetPackage, callerPackage, containerPackages)
  ├─ target 不在容器内            → SYSTEM        （交回系统）
  ├─ target == callerPackage      → SAME_PROCESS  （本进程起）
  └─ 其它容器内包                 → CROSS_PROCESS （走中转）
```

#### 3.2 线协议（`CrossProcProtocol`）

不依赖隐藏 AIDL，自己定两个描述符：

| 描述符 | code | 参数 | 应答 |
|---|---|---|---|
| `opengbox.crossproc.IBroker` | 1 BIND | caller, target, class, intentUri | `int flag + binder` |
| 同上 | 2 UNBIND | 同上（intentUri 空） | void |
| 同上 | 3 START | 同上 | `int ok` |
| `opengbox.crossproc.IProcessAgent` | 1/2/3 | 同上 | 同上 |
| 两者 | 4 PING | — | `int 1` |

Intent 用 `Intent.toUri(URI_INTENT_SCHEME)` 序列化，丢了就用组件名重建。

#### 3.3 进程侧（目标进程 `:g5`）

`SlotService5` 是 manifest 里声明了 `android:process=":g5"` 的常驻 Service，
`onBind` 返回 `ProcessAgent`。后者的 `CODE_BIND` 会调用
`GuestServiceHost.bindAndGet(intent, caller)`：解析组件 → 实例化 → `Service.attach` →
`onCreate` → `onBind` → 返回 IBinder，并把连接计数 +1（对应 `unbindComponent` 减一）。

#### 3.4 主进程侧（中转）

`ContainerBrokerService.onBind` 返回 `CrossProcessBroker`：

1. `slotOf(target)` 查登记表 → `SlotProcesses.indexFor(slot)`；
2. `agentFor(index)`：缓存里没有就 `bindService(SlotServiceN)`（**这就是把进程叫起来的动作**），
   用 `SelfServiceConnector` 有界等待（5 秒）拿到 Agent；
3. 把请求转发给 Agent，回传 binder。

#### 3.5 调用方侧（`:g3`）

`CrossProcClient.bind()` **立即返回 true**（符合 `bindService` 语义），后台线程里：

```
连接 Broker（首次）→ transact(BIND) → 主线程回调 conn.onServiceConnected(component, binder)
```

`unbind` / `startService` 同理；`GuestContext` 只在路由判定为 CROSS_PROCESS 时才走这条路径。

---

#### 3.6 回调 binder 代理与死亡通知

跨进程 bind 之后有两个"细活"，本轮补齐：

**（1）回调 binder 代理（双向）**

线协议新增 `CODE_WATCH` / `CODE_UNWATCH` 与描述符 `opengbox.crossproc.IDeathNotifier`。
调用方在 WATCH 请求里**把自己的回调 binder 写进 parcel**：

```
:g3 的 DeathNotifierBinder ──(写进 WATCH 请求)──▶ 主进程（内核生成代理）──▶ 保存
                                                          目标进程死亡时反向 transact onDied
                                            ◀──────────────┘
:g3 的 onDied → ServiceConnection.onServiceDisconnected
```

这条链路本身就是"回调 binder 跨进程代理"的完整验证：binder 从 `:g3` 出发，
经主进程保存，最后由主进程发起反向调用落回 `:g3`。

**（2）死亡通知（两条路同时上）**

| 路径 | 机制 | 特点 |
|---|---|---|
| 本地 | 对拿到的 binder `linkToDeath` | 内核级，最快；不需要中转 |
| 远端 | 主进程对 Agent `linkToDeath` → 反向 transact notifier | 顺带丢掉中转站的死 Agent 缓存 |

去重：`Binding.notified` 标记，任一路径先到只回调一次。

主进程侧还要处理"缓存里的 Agent 已死"：

```
onAgentDied(processIndex):
  agents.remove(index)                 ← 下次 bind 会重新拉起进程（否则拿到死 binder）
  watchers.takeDead(index)             ← 取出该进程所有观察者
  → 逐个 notifyDied(notifier, pkg, cls)
```

`DeathWatchRegistry` 是纯逻辑：同一 `(进程, 目标, 类)` 只保留最后一个观察者
（避免重复通知），`takeDead` 一次性取走并清空。

---

### 4 真机验收清单

| # | 动作 | 期望日志 / 现象 |
|---|---|---|
| 1 | 启动 A（`:g3`），A 去 bind microG 的服务 | `crossproc: bind com.google.android.gms/…` |
| 2 | 同上 | 主进程 `broker: 已连接 :g5（SlotService5）` + `:g5` 进程被创建 |
| 3 | 同上 | `crossproc: 已提供给 com.example.a → com.google.android.gms/…`（`:g5` 侧日志） |
| 4 | A 的内页拿到 binder 后调用 | 调用真正落到 `:g5`：`adb shell ps` 里 `:g5` 的 pid 与 A 不同，且方法生效 |
| 5 | A 解绑 | `broker code=2`；`:g5` 侧 `service 停止：…`（无其它连接时） |
| 6 | microG 已在 `:g5` 起过，A 再次 bind | 直接复用（不再重复 `bindService(SlotService)`） |
| 7 | A 连上后杀掉 `:g5` 进程（`adb shell kill <pid>`） | A 收到 `onServiceDisconnected`；日志 `crossproc: onServiceDisconnected …` |
| 8 | 同上 | 主进程日志 `broker: :gN 已死亡，通知 N 个调用方`；再次 bind 会把进程重新拉起 |
| 9 | A 解绑 | `broker code=6`（UNWATCH）+ `code=2`（UNBIND）；登记表清空 |

```powershell
adb logcat -s OpenGBoxTrace | Select-String "crossproc|broker|agent|slot service"
adb shell ps -A | Select-String "com.tony.opengbox"
```

---

### 5 已知限制

1. **AIDL 方法参数里的 callback binder**：内核会自动代理（这条路本来就通），
   本轮补的是"经主进程保存、稍后反向调用"的那种（死亡通知即为此形态）。
2. **`startService` 的 `onStartCommand` 返回值不跨进程**（只回 bool）。
3. **进程常驻**：`SlotService` 是 `START_STICKY`，被拉起后会常驻到系统回收；
   当前没有"空闲超时回收"策略。
4. **每次跨进程 bind 有一次进程唤醒成本**（首次 100~500 ms，取决于 APK 大小与 native 解包）。
5. **死亡通知只覆盖 Service 所在进程整体死亡**；单个 Service 被 `stopService` 不会触发
   `onServiceDisconnected`（与真实 Android 一致）。
6. **仅 Context.bindService 路径**：`Activity.bindService` 仍走 AMS（与第二十部分一致）。

---

### 6 代码地图

| 文件 | 职责 |
|---|---|
| `runtime/crossproc/CrossProcProtocol.kt` | 线协议、`ServiceRoute`、`SelfServiceConnector`、`BinderCall` |
| `runtime/crossproc/ProcessAgent.kt` | 目标进程内的代理（起 Service、回传 binder） |
| `runtime/crossproc/SlotServices.kt` | 8 个槽位常驻 Service |
| `runtime/crossproc/ContainerBrokerService.kt` | 主进程中转站 |
| `runtime/crossproc/CrossProcClient.kt` | 调用方异步客户端 |
| `runtime/GuestContext.kt` | 按 `ServiceRoute` 分流 |
| `runtime/GuestServiceHost.kt` | `bindAndGet` / `unbindComponent` / `startAndForget` |
| `core/src/main/AndroidManifest.xml` | 8 个 `:gN` Service + 主进程 Broker Service |

---

### 7 与 GBox 的对照

| 维度 | GBox | 现在 |
|---|---|---|
| 中转层 | `servicehook`（Binder 包装/解包、MediaSession 代理等） | `ContainerBrokerService` + `ProcessAgent` |
| 进程唤醒 | 组件桩（1,200 个） | 8 个 `SlotServiceN` |
| 回调代理 | 有（`servicehook/utils`） | ✅ 本轮（WATCH/UNWATCH + notifier 反向调用） |
| 死亡通知 | 有 | ✅ 本轮（本地 linkToDeath + 远端 notifier，去重） |

---

### 8 小结

- 现在 `:g3` 能把 `:g5` 里的 Service 起起来并拿到**真正跨进程**的 Binder；
- **回调 binder 可双向代理**（调用方把 notifier 交给主进程保存，死亡时反向调用）；
- **死亡通知已通**：本地 `linkToDeath` + 远端 notifier 双路，去重后回调
  `onServiceDisconnected`，并顺带清掉中转站的死 Agent 缓存；
- 三个参与方（调用方 / 中转 / 目标）都只用公开的 `Parcel`/`IBinder` API，没有隐藏 AIDL 依赖。

---


# 第二十二部分 商店管线

> 时间：2026-12-04
> 目标：补上"把 Play 分发的应用装进容器"这条链路。
> 本轮完成 **目录 → 下载（校验）→ split/OBB 安装 → 运行时合并** 全链路，
> UI 也在设置里可用；**不含**任何商店协议实现与专有 APK 源（见 §2）。

---

### 1 为什么"商店管线"的核心不是协议

GBox 的做法是：内置真 Play 商店 + 自己实现一套 Play 协议客户端（docs/05）。
其中**真正决定"能不能装成功"**的不是协议，而是容器能不能处理 Play 的产物形态：

| Play 产物形态 | 容器必须做到 |
|---|---|
| 单个 `base.apk` | 早已支持 |
| `base.apk` + `split_config.*.apk`（密度/语言/ABI） | 类加载器多路径、Resources 合并、native 库从 split 里解 |
| `main.<ver>.<pkg>.obb` | 落到 guest 看得到的 obb 目录（native 映射） |

所以本轮先把这三件事做扎实，协议部分留成**目录 JSON**这个接口：
谁都能产出这份 JSON（自建分发站、Aurora 类客户端、内网同步工具），管线本身不用改。

---

### 2 分层

```
StoreCatalog（目录 JSON，纯逻辑解析）
      │  apps[].files[] = { url, kind: BASE|SPLIT|OBB, sha256?, size? }
      ▼
StorePlanner（下载计划，纯逻辑）
      │  base.apk / split-0.apk / split-1.apk / obb/<原文件名>
      ▼
DownloadPipeline（IO）
      │  先写 *.part，边下边算 sha256 → 校验通过才 rename；失败删半成品
      ▼
StoreInstaller（IO）
      │  base → apps/<pkg>/base.apk
      │  split → apps/<pkg>/split-N.apk
      │  obb  → data/<pkg>/external/obb/<name>（= guest 的 Android/obb/<pkg>）
      ▼
运行期（GuestAppRuntime）
         DexClassLoader 多 dexPath + AssetManager 逐个 addAssetPath
         + native 从 base/split 一起解 + ApplicationInfo.splitSourceDirs
```

---

### 3 关键实现细节

#### 3.1 目录 JSON

```json
{
  "releaseTag": "t1",
  "apps": [{
    "id": "demo", "packageName": "com.example.demo", "label": "演示", 
    "versionName": "1.2.3", "versionCode": 123,
    "files": [
      {"url": "https://…/base.apk", "kind": "BASE", "sha256": "…", "size": 1000},
      {"url": "https://…/split_config.arm64_v8a.apk", "kind": "SPLIT"},
      {"url": "https://…/main.123.com.example.demo.obb", "kind": "OBB"}
    ]
  }]
}
```

解析规则（都有单测）：

- 必须有 `packageName` 且 `files` 里至少一个 `kind=BASE`，否则整条丢弃；
- `kind` 缺省 = `BASE`；
- `sha256` 统一小写；
- `url` 支持 `https://`、`http://`、`file://`。

#### 3.2 下载

- `.part` 临时文件 → `Hashes.copyAndHash`（边下边算）→ 校验 sha256/大小 → rename；
- 已存在且校验通过的文件直接复用（重复点安装不会重复下载）；
- 失败即删半成品，不留垃圾。

#### 3.3 安装

- 先 `ApkInspector.inspect(base)`，并**校验目录声明的包名与 APK 实际包名一致**（防装错包）；
- 清掉旧的 `split-*.apk` 再写新的（避免上一版残留导致资源冲突）；
- 体积记为 base + splits 之和；
- `InstalledApp.splits` 持久化到 `apps.json`（旧数据缺字段时默认空，向后兼容）。

#### 3.4 运行期合并

| 需要合并的东西 | 做法 |
|---|---|
| dex / 类 | `DexClassLoader(dexPath = base + splits 用 `File.pathSeparator` 连接)` |
| 资源 | `AssetManager.addAssetPath` 对 base 与每个 split 各调一次 |
| native 库 | `GuestNativeLibs.extract(apks)`：base 与 split 的 `lib/<abi>/*.so` 一起解 |
| 让 guest 自己看到 split | `ApplicationInfo.splitSourceDirs / splitPublicSourceDirs / splitNames` |

---

### 4 与 GBox 的对照

| 项 | GBox | 现在 |
|---|---|---|
| 商店来源 | 内置真 Play 商店（40.0.13）+ 自研协议客户端 | 目录 JSON（可接任意来源） |
| split 安装 | ✅ | ✅ 本轮 |
| OBB | ✅ | ✅ 本轮（native 已映射 obb 路径） |
| 自动更新 / 状态同步 | ✅ | ❌ |
| 购买/评价 | ✅ | ❌（不做） |

---

### 5 真机验收清单

| # | 动作 | 期望 |
|---|---|---|
| 1 | 设置 → 商店管线 | 显示"目录来源"；内置样例为空并给出提示 |
| 2 | 填入一份自建目录地址 → 保存并刷新 | 列表出现条目（label/版本/大小/"含 N 个 split"） |
| 3 | 点"下载并装进容器" | 阶段文字：下载 base → 下载 split-N → 安装到容器 → 完成 |
| 4 | 安装完成后启动该应用 | 日志 `配置 split：N 个`；应用不因缺资源/缺类崩溃 |
| 5 | 有 OBB 的应用 | `adb shell ls files/container/users/0/data/<pkg>/external/obb` 里有文件；游戏不黑屏 |
| 6 | 重复点安装 | 已下载文件复用（"已存在且校验通过"），安装走覆盖 |
| 7 | 目录里 `sha256` 写错 | 安装中止并提示"sha256 不匹配"，容器里不留残包 |

```powershell
adb logcat -s OpenGBoxTrace | Select-String "store|split|obb"
```

---

### 6 已知限制

1. **不含商店协议**：没有 Play 的搜索/详情/购买/自动更新；目录 JSON 由外部产出。
2. **不做增量更新**：整包重下；没有 `patch`/`delta` 支持。
3. **不做 ABI 择优**：目录里给哪些 split 就下哪些（由目录制作者决定）。
4. **OBB 不做版本校验**：文件名按原样落盘，不检查 `main.<ver>` 是否与 versionCode 匹配。
5. **没有断点续传**：`.part` 不保留（失败重头下）。
6. **签名校验只记录不执行**：`signatures` 会存下来，但不做"必须与某指纹一致"的强制。

---

### 7 代码地图

| 文件 | 职责 |
|---|---|
| `store/StoreModels.kt` | 目录解析、`FileKind`、下载计划（纯逻辑） |
| `store/DownloadPipeline.kt` | http/file 下载 + 边下边校验 |
| `store/StoreInstaller.kt` | base/split/obb 落盘与登记 |
| `store/StoreManager.kt` | 门面：取目录 → 规划 → 下载 → 安装；`StoreSettings` |
| `runtime/GuestLoader.kt` | 多 APK DexClassLoader |
| `runtime/GuestAppInstance.kt` | 资源合并、split 的 ApplicationInfo、native 解包 |
| `app/ui/store/*` | 商店页与 ViewModel |
| `core/src/main/assets/store/catalog.json` | 内置样例目录（含使用说明） |

---

### 8 小结

- 商店管线的"硬骨头"（split / OBB / 校验）已经打通，装 Play 形态的包不再缺件；
- 商店"协议"被收敛成一份 JSON，接谁都可以；
- 下一步若要做"像商店那样用"，需要的是**目录生产者**（协议客户端）与**更新检查**，
  而不是再改容器。

---


# 第二十三部分 多开与更新检查

> 时间：2026-12-04
> 目标：GBox 的两项"日常功能"——同一应用开多份（100 槽位多开）、商店条目的更新提示。
> 本轮把两件事都做到可用，并在文档里写清各自的能力边界。

---

### 1 多开

#### 1.1 语义

"多开"= **同一个 APK，多份完全隔离的运行环境**：

| 维度 | 实例 1 | 实例 2 |
|---|---|---|
| APK | `apps/<pkg>/base.apk` | `apps/<pkg>#2/base.apk` |
| 数据 | `data/<pkg>/{files,cache,databases,external}` | `data/<pkg>#2/…` |
| 槽位（进程） | 槽位 `s1` → `:gN` | 槽位 `s2` → `:gM` |
| 虚拟 uid | 10001 | 10003（各自独立） |
| 类加载器 / Application | 各自一份（缓存键 = `instanceKey`） | 各自一份 |

guest 始终以为自己是 `/data/data/<pkg>`：两个实例看到的路径**一样**，落盘位置不同 ——
这正是多开该有的样子（应用内部没有任何"我被复制了"的线索）。

#### 1.2 数据结构

`InstalledApp` 新增 `instanceId`：

```kotlin
val instanceKey: String   // 1 → "com.foo"；2 → "com.foo#2"
val displayLabel: String  // 1 → "Foo"；2 → "Foo (2)"
```

`apps.json` 里每条记录多了 `instanceId` 字段；旧数据缺该字段时按 `1` 读取（向后兼容）。

`AppRegistry` 的键从"包名"变成"(包名, 实例)"：

| 方法 | 说明 |
|---|---|
| `find(pkg)` | 默认实例（1 号；没有 1 号时取该包第一个） |
| `find(pkg, instanceId)` | 指定实例 |
| `instancesOf(pkg)` | 该包所有实例（按实例号排序） |
| `allocateInstanceId(pkg)` | 最小空闲实例号，上限 8 |
| `remove(pkg, instanceId = 1)` | 只删该实例 |

#### 1.3 创建副本

`AppInstaller.createInstance(source)`：

1. `allocateInstanceId` → 新实例号；
2. 复制 `base.apk` 与所有 split 到 `apps/<pkg>#N/`（**不复制应用数据**：副本是"新装一份"）；
3. 复制图标；
4. 分配新的槽位与虚拟 uid；
5. 写登记表。

入口在应用详情页的「多开」按钮。

#### 1.4 运行期

| 环节 | 处理 |
|---|---|
| 缓存 | `GuestAppRuntime` 以 `instanceKey` 为键：同包名不同实例各有一份 loader/context/Application |
| 存储 | `GuestStorage(root, pkg, instanceId)` → `data/<pkg>#N` |
| native IO 规则 | 每个实例首次启动时按自己 `hostDataDir` 下发（同进程多实例会互相覆盖，见 §3） |
| 启动 | `ContainerRuntime` 把 `EXTRA_INSTANCE` 带给容器页；`ProxyActivity` 按 `(pkg, instance)` 找登记 |
| 服务 | `GuestServiceHost` 遇到"同包名"时解析到**调用方所在实例**（多开不串台） |
| 跳转 | `AmHook` 带上默认实例号（1 号），跨实例深链暂不支持 |

#### 1.5 上限与限制

- 每个应用最多 **8 个实例**（`AppRegistry.MAX_INSTANCES`）；
- 槽位仍来自 `MAX_SLOTS = 16`，与进程数（8）取模，因此第 9 个实例起会与其它实例共享进程；
- **同进程内多实例的 native IO 规则会互相覆盖**（规则是进程级的）——这是多实例最需要注意的坑，
  见 §3 与 §4。

---

### 2 更新检查

#### 2.1 规则（纯逻辑）

```kotlin
UpdateChecker.plan(catalog, installed):
  未安装                → NEW
  catalog.versionCode > installed.versionCode → UPDATE
  其它（含相等/更旧）    → UP_TO_DATE
多开：以 1 号实例的 versionCode 为准
```

"更旧也算最新"是刻意的：容器里可能手动装了比目录更新的 APK，这时不该提示"可更新"。

#### 2.2 UI

商店页每条：

- 可更新 → 标题右侧"可更新"标记，按钮变成 **"更新到 x.y"**；
- 未安装 → "下载并装进容器"；
- 最新 → "重新下载安装"（允许强刷）。

刷新目录时会自动跑一次检查，所以"改目录 → 刷新 → 直接看到可更新"。

---

### 3 与 GBox 的对照

| 项 | GBox | 现在 |
|---|---|---|
| 多开方式 | 100 槽位，`stubId = userId*100000 + idx` | `instanceId` + 槽位（上限 8 实例 / 16 槽位） |
| 每实例 APK/数据目录 | ✅ | ✅ (`#N` 后缀) |
| 每实例虚拟 uid | ✅ | ✅ |
| 进程隔离 | 每 App 一个 `:vlappXX` | 每槽位一个 `:gN`（8 个） |
| 更新检查 | 商店内自动更新 | 目录版本比对 + 手动/自动提示 |

---

### 4 已知限制

1. **同进程多实例的 native IO 规则会互相覆盖**：规则是按进程下发的，若两个实例恰好落在同一个 `:gN`，
   后启动的实例会覆盖前者的映射。规避：让实例数 ≤ 进程数（8），或后续把规则改成"按包名多份"。
2. **跨实例深链不支持**：`AmHook` 只带 1 号实例；从 A 实例跳到同包 B 实例不会发生。
3. **副本不复制数据**：不做"从实例 1 迁移数据到实例 2"。
4. **更新不保留数据**：更新是覆盖安装（APK/split 替换），数据目录保留 —— 与 Play 行为一致。
5. **多开上限 8**，槽位上限 16：想开更多需要同时调大两处常量与进程数。
6. **目录决定版本**：更新检查不发起任何网络请求，只比较"目录里写的"和"容器里装的"。

---

### 5 真机验收清单

| # | 动作 | 期望 |
|---|---|---|
| 1 | 详情页点「多开」 | 网格出现 "Foo (2)"；`apps.json` 里该包两条记录，`instanceId` 1/2 |
| 2 | 启动实例 1，登录/产生数据 | `data/com.foo/` 有文件；`data/com.foo#2/` 仍为空 |
| 3 | 启动实例 2 | 日志 `container page in process=…:gM`（与实例 1 不同）；应用表现为"全新安装" |
| 4 | 两个实例同时在线 | 各自数据互不可见；`ps` 里两个 pid |
| 5 | 删除实例 2 | 实例 1 数据与 APK 不受影响 |
| 6 | 商店页刷新 | 已装旧版条目出现"可更新"，按钮为"更新到 x.y"；点后版本号变化，数据保留 |

```powershell
adb shell run-as com.tony.opengbox cat files/container/users/0/apps.json
adb shell run-as com.tony.opengbox ls files/container/users/0/data
adb logcat -s OpenGBoxTrace | Select-String "container page in process|多开"
```

---

### 6 代码地图

| 文件 | 职责 |
|---|---|
| `model/InstalledApp.kt` | `instanceId` / `instanceKey` / `displayLabel` |
| `storage/AppRegistry.kt` | (包名, 实例) 键、`instancesOf`、`allocateInstanceId`、上限 |
| `storage/ContainerPaths.kt` | `apps/<pkg>#N`、`data/<pkg>#N` |
| `installer/AppInstaller.kt` | `createInstance`、按实例卸载 |
| `runtime/GuestStorage.kt` | 每实例数据目录 |
| `runtime/GuestAppInstance.kt` | 缓存键 = `instanceKey` |
| `runtime/GuestContext.kt` / `GuestServiceHost.kt` | 实例号透传与服务解析 |
| `runtime/ProxyActivity.kt` / `ContainerRuntime.kt` / `hook/AmHook.kt` | `EXTRA_INSTANCE` 路由 |
| `store/UpdateChecker.kt` | 更新规则（纯逻辑） |
| `app/ui/store/*` | 可更新标记与"更新到 x.y" |
| `app/ui/detail/AppDetailSheet.kt` | 「多开」按钮 |

---

### 7 小结

- **多开**：同包名多实例，APK/数据/槽位/uid 全隔离；上限 8 实例，缓存键与存储路径都改成实例级；
- **更新检查**：目录版本与登记表比对，商店页直接给出"可更新 / 更新到 x.y"；
- 最大的遗留坑写在 §4.1：**同进程多实例的 native IO 规则互相覆盖**。要彻底解决，需要把
  `io_redirect.cpp` 的规则从"进程级一张表"改成"按包名分组的多张表"，这属于 native 层改造。

---


# 第二十四部分 native 规则分组、角标与快捷方式

> 时间：2026-12-04
> 目标：收掉上一轮留下的隐患（多实例同进程时 native IO 规则互相覆盖），
> 并补齐两项"看起来小、但用户天天碰到"的体验：桌面角标、桌面快捷方式。

---

### 1 native IO 规则：从"进程一张表"到"按包名分组"

#### 1.1 原来的问题

`nativeSetRules(...)` 的实现是 **清空全局表再填**：

```cpp
std::lock_guard<std::mutex> lock(g_mutex);
g_pkg = p;
g_rules.clear();          // ← 问题在这里
```

一个进程里跑两个应用时，第二个应用下发规则会把第一个的规则**全部抹掉**，
表现是"A 应用突然读到了自己的真实路径 / 或读到了 B 的目录"。

#### 1.2 改法

```cpp
std::map<std::string, std::vector<Rule>> g_rules_by_pkg;  // 包名 → 规则组
std::vector<Rule> g_rules;                                // 扁平查找表（按前缀长度降序）
```

- 新增 JNI `nativeAddRule(pkg, guestPath, hostPath)`：只动**该包**的规则组，重复前缀幂等覆盖；
- 新增 JNI `nativeClearRules(pkg)`：只清该包（重装/换目录时用）；
- 每次变更后 `rebuild_locked()` 重建扁平表，并按 guest 前缀长度**降序**排序，
  保证最长前缀优先命中（`/data/user/0/com.foo` 不会被 `/data/data/com.foo` 之类误抢）。

Kotlin 侧把"有哪些前缀"抽成纯逻辑 `GuestPathRules`：

| 输入 | 生成的规则 |
|---|---|
| `/data/data/<pkg>` | `/data/data/<pkg>`、`/data/user/0/<pkg>`、`/data/user_de/0/<pkg>` → 同一个 host 目录 |
| `…/Android/data/<pkg>` | 该前缀本身，外加 `…/Android/obb/<pkg>` → `<host>/obb`、`…/Android/media/<pkg>` → `<host>/media` |

`NativeIo.applyRules` 现在的顺序是：**先 `clearRules(pkg)`，再逐条 `addRule`** —— 幂等、且不影响别的包。

#### 1.3 多开仍然需要"不同进程"

同一包名的两个实例，guest 前缀**完全一样**（都是 `/data/data/com.foo`），
native 分组救不了这种歧义。所以补上进程分配规则：

```kotlin
SlotProcesses.indexForInstance(instanceId) = ((instanceId - 1) % 8) + 1
```

实例号 1..8 与进程 `:g1..:g8` 一一对应 —— 同包名的不同实例**必然**在不同进程，
与槽位取模的旧算法解耦（槽位仍用于 uid/槽记录）。不同包的应用可以共享进程，
这时各包各自的规则组互不干扰。

---

### 2 桌面角标

Android 没有"第三方应用直接设角标"的公开 API，只有两条路：

1. **通知自带数字**（`Notification.number`）：AOSP 与多数启动器（含华为桌面）会显示，
   这是唯一"正规"的来源；
2. **厂商启动器广播**：无公开文档、随版本变化，只能 best-effort。

实现：

| 位置 | 行为 |
|---|---|
| `NotificationBridge.post` | guest 通知里的 `number > 0` 就 `setNumber(...)` 透传；否则按"该应用当前通知数"计 |
| `BadgePusher` | 维护每个 guest 的角标数；notify 递增、cancel 递减，然后广播 |
| `BadgeTargets` | 覆盖华为（两种 action）、AOSP `BADGE_COUNT_UPDATE`、三星、小米；extras 一律用**宿主包名**（写 guest 包名桌面永远认不到） |
| 失败处理 | 每条广播独立 `try/catch`，角标失败绝不影响通知本身 |

---

### 3 桌面快捷方式

容器应用不在系统 PackageManager 里，系统不会自动生成图标，所以要自己"发布快捷方式"：

```
ShortcutPublisher.publish(app)
  ├─ Intent → SlotProcesses.componentForInstance(host, app.instanceId)
  │            + EXTRA_PACKAGE / EXTRA_COMPONENT / EXTRA_INSTANCE
  ├─ 图标：容器内的 icon.png 解码成 Bitmap（不依赖 FileProvider）
  ├─ 首选 requestPinShortcut（钉到桌面，多数国产桌面支持）
  └─ 不支持则退回 pushDynamicShortcut（长按宿主图标可见）
```

入口：应用详情页的「添加到桌面」；`ShortcutPublisher.remove()` 用于卸载时清理。

---

### 4 与 GBox 的对照

| 项 | GBox | 现在 |
|---|---|---|
| native IO 规则 | 单应用一张表（每个 App 一个进程，所以够用） | 按包名分组（支持同进程多应用） |
| 多开进程分配 | 每 App 一个 `:vlappXX` | 按实例号分配 `:gN`（1..8 一一对应） |
| 角标 | 厂商适配 | 通知 number + 厂商广播 best-effort |
| 快捷方式 | 有 | 有（钉桌面 / 长按菜单） |

---

### 5 真机验收清单

| # | 动作 | 期望 |
|---|---|---|
| 1 | 同一进程里跑两个不同应用（让它们实例号相同，例如都是 1 号） | 各自读写自己在 `data/<pkg>` 下的文件，互不串台（日志 `IO 规则下发：成功` 各一条） |
| 2 | 同一应用开两个实例并同时启动 | 两个不同 `:gN`、不同 pid；`data/<pkg>` 与 `data/<pkg>#2` 各自独立 |
| 3 | 让 guest 发 3 条通知 | 宿主通知栏有 3 条；支持的桌面显示角标 3 |
| 4 | guest 取消全部通知 | 角标归零 |
| 5 | 详情页点「添加到桌面」 | 桌面出现图标；点击进入该实例的容器页 |
| 6 | 双实例各加一个快捷方式 | 两个图标分别进各自实例 |

```powershell
adb logcat -s OpenGBoxTrace | Select-String "IO 规则下发|container page in process|notify|badge"
```

---

### 6 已知限制

1. **角标的厂商广播不保证生效**：无公开文档，桌面升级即可能失效；能保证的只有通知 `number`。
2. **快捷方式不支持自定义图标细节**（圆角/自适应图层）：直接使用容器里保存的 PNG。
3. **同进程多应用仍共用一个 native hook 集合**（映射表分组了，但 hook 是进程级的）：
   若将来出现"某应用要求进程内只有自己"的检测，需要进一步做进程独占。
4. **实例号 > 8** 会与 1 号实例复用进程 —— 但实例上限本来就是 8，暂不构成问题。

---

### 7 代码地图

| 文件 | 职责 |
|---|---|
| `core/src/main/cpp/io_redirect.cpp` | 按包名分组的规则表、`nativeAddRule`/`nativeClearRules`、最长前缀优先 |
| `runtime/GuestPathRules.kt` | 规则展开（纯逻辑） |
| `runtime/NativeIo.kt` | 下发规则（先清本包再逐条加） |
| `runtime/SlotProcesses.kt` | `indexForInstance`、`componentForInstance` |
| `runtime/BadgePusher.kt` | 角标计数 + 厂商广播；`BadgeTargets` 纯数据 |
| `runtime/NotificationBridge.kt` | 透传 `number` 并推角标 |
| `runtime/ShortcutPublisher.kt` | 快捷方式发布/移除 |
| `app/ui/detail/AppDetailSheet.kt` | 「添加到桌面」入口 |

---

### 8 小结

- **规则分组**解决了"同进程多应用互相覆盖"，**实例号分进程**解决了"同包名多实例本来就没法分"；
- **角标**以通知 `number` 为准、厂商广播兜底；**快捷方式**钉桌面或退回长按菜单；
- 上一轮文档里标的那个隐患（§4.1 "同进程多实例规则互相覆盖"）到此关闭，剩余风险只剩
  "native hook 集合仍是进程级"这一条。

---


# 第二十五部分 进程独占、悬浮窗与无障碍代理

> 时间：2026-12-04
> 目标：把上一轮列出的最后两项补齐 ——
> ① native hook **进程独占**（应对"进程里还有别的应用"这类检测）；
> ② **悬浮窗 / 悬浮球** 与 **无障碍代理**。

---

### 1 进程独占

#### 1.1 为什么"独占"比"分组"更进一步

上一轮把 native IO 规则按包名分组，解决了"同进程多应用互相覆盖"。
但 hook 本身是**进程级**的：一个进程里只要有两个应用，它们的 `open/stat/属性` 都会经过
同一套 hook，且 `NativeIo.processOwner` 这类身份信息也只能有一个。
对"进程内只允许自己"的检测来说，这是一条可见的尾巴。

所以本轮把进程数提到 **16**，并用一张**持久化分配表**让每个 guest 实例尽量独占一个 `:gN`：

```
ProcessSlotTable（纯逻辑） + ProcessSlotStore（SharedPreferences）
  assign(instanceKey, hint) → (index, exclusive)
    1) 已分配过 → 复用
    2) hint 空着 → 用它（hint = 按实例号算的保底值）
    3) 否则取编号最小的空闲进程
    4) 全满 → 占用最少的进程（共享），exclusive = false
```

`exclusive` 会一路透出：`LaunchResult.Proxied` 的文案里带"（共享进程）"，
`ProcessAgent`/跨进程 broker 与 `ContainerRuntime` 都用**同一张表**取下标，
保证"启动 → 跳转 → 跨进程 bind"落在同一个 `:gN`。

#### 1.2 native 侧：声明进程归属

`io_redirect.cpp` 新增：

```cpp
JNIEXPORT jboolean nativeSetProcessOwner(pkg);   // 首次声明成功；已被别人占用返回 false
JNIEXPORT jstring  nativeProcessOwner();          // 当前归属（空串=未声明）
```

`GuestAppInstance` 构建时调用，日志会出现两种之一：

```
进程独占：com.example.chat
进程已被 com.example.chat 占用：本应用与它共享 native hook
```

第二种就该考虑：把应用换到一个空闲槽位（或降低同时运行的应用数）。

#### 1.3 进程数与代价

| 项 | 之前 | 现在 |
|---|---|---|
| guest 进程 | 8（`:g1..:g8`） | **16**（`:g1..:g16`） |
| 组件桩 | 8 Activity + 8 Service | 16 + 16（manifest 共 32 处 `android:process`） |
| 分配策略 | `instanceId % 8` | 独占分配表（可持久、可共享、可释放） |

---

### 2 悬浮窗与悬浮球

#### 2.1 为什么必须在宿主侧申请

`SYSTEM_ALERT_WINDOW` 是**按 uid 授予**的特殊权限。guest 代码调
`WindowManager.addView(TYPE_APPLICATION_OVERLAY)` 时用的是**容器进程的 uid**，
所以只要宿主拿到这个权限，guest 的悬浮窗就跟着可用 —— 这也是容器里唯一可行的做法。

`OverlaySupport`：

| 方法 | 用途 |
|---|---|
| `status(context)` | 是否已授权 + 说明（含"guest 悬浮窗也随之生效"） |
| `requestIntent(context)` | 跳 `ACTION_MANAGE_OVERLAY_PERMISSION`（带 package） |

#### 2.2 悬浮球（`FloatingDockService`）

宿主自己的悬浮球，同时也是**权限通路的活体验证**：

- 前台服务（`foregroundServiceType="specialUse"`）+ 常驻通知；
- `TYPE_APPLICATION_OVERLAY`（API 26+）/ `TYPE_PHONE`（更低）；
- 可拖动、点击回容器首页；
- 未授权时直接 `stopSelf()`，不静默失败。

设置页「悬浮球 / 悬浮窗权限」一行：
未授权 → 点一下去授权；已授权 → 点一下显示/停止悬浮球。

---

### 3 无障碍代理

#### 3.1 现实约束

Android 只允许**系统**绑定 manifest 里声明的 `AccessibilityService`。
容器里的 guest 连 PackageManager 都没进，更不可能注册无障碍服务。
所以做法是：**宿主声明一个**，由用户手动启用，容器内的能力查询经由它转发。

#### 3.2 实现与边界

| 项 | 内容 |
|---|---|
| 服务 | `AccessibilityBridgeService`（`BIND_ACCESSIBILITY_SERVICE` 保护） |
| 配置 | `res/xml/opengbox_accessibility.xml`：只订阅 `typeWindowStateChanged`，`canRetrieveWindowContent="false"` |
| 状态查询 | `AccessibilitySupport.isEnabled()`：先看服务是否已连接，再兜底读 `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` |
| 跳转 | `AccessibilitySupport.openSettings()` → `ACTION_ACCESSIBILITY_SETTINGS` |

**明确不做**：不读取界面内容、不模拟点击、不采集任何用户数据。
（`canRetrieveWindowContent=false` 是硬约束，不是"暂时关掉"。）

#### 3.3 已知限制（必须说清）

guest 应用如果自己声明了 `AccessibilityService`，在容器里**仍然拿不到系统绑定**；
目前能做的是"能力可用性转发"，不是"把 guest 的无障碍服务跑起来"。
要做到后者，需要在宿主侧实现一套无障碍服务的注册表 + 事件分发，属于另一个量级的工程。

---

### 4 真机验收清单

| # | 动作 | 期望 |
|---|---|---|
| 1 | 连续启动 3 个不同应用 | `ps` 出现 `:g1/:g2/:g3`（互不共享）；日志各出现一次 `进程独占：<pkg>` |
| 2 | 启动第 17 个（或把进程占满后） | 文案出现"（共享进程）"，日志出现"进程已被 … 占用" |
| 3 | 设置 → 悬浮球（未授权） | 打开系统"显示在其他应用上层"页面 |
| 4 | 授权后回到设置再点 | 桌面出现可拖动的 G 球；点击回到容器首页；再点关闭 |
| 5 | guest 应用尝试 `TYPE_APPLICATION_OVERLAY` | 悬浮窗能显示（因为权限在 uid 上） |
| 6 | 设置 → 无障碍代理 | 跳到无障碍设置页；开启后状态变"已启用" |
| 7 | 关闭无障碍 | 状态回到"未启用" |

```powershell
adb shell ps -A | Select-String "com.tony.opengbox"
adb logcat -s OpenGBoxTrace | Select-String "进程独占|共享 native hook|floating dock|accessibility"
adb shell dumpsys accessibility | Select-String "opengbox"
```

---

### 5 与 GBox 的对照

| 项 | GBox | 现在 |
|---|---|---|
| 进程模型 | 每 App 一个 `:vlappXX`（64 个） | 16 个 `:gN` + 独占分配表 |
| native hook 归属 | 一 App 一进程 → 天然独占 | 分配表保证独占；共享时明确告警 |
| 悬浮窗 | 宿主权限 + 容器内可用 | 同（含悬浮球验证） |
| 无障碍 | 有代理层 | 能力可用性转发（不读内容、不代点） |

---

### 6 代码地图

| 文件 | 职责 |
|---|---|
| `runtime/ProcessSlotStore.kt` | `ProcessSlotTable`（纯逻辑）+ SharedPreferences 持久化 |
| `runtime/SlotProcesses.kt` | 16 进程常量、入口页/服务类名、当前进程下标 |
| `runtime/SlotActivities.kt` / `crossproc/SlotServices.kt` | 16 + 16 个空壳组件 |
| `core/src/main/AndroidManifest.xml` | 32 处 `android:process` + 悬浮球/无障碍服务声明 |
| `runtime/ContainerRuntime.kt` / `hook/AmHook.kt` / `crossproc/ContainerBrokerService.kt` | 统一用分配表取进程下标 |
| `core/src/main/cpp/io_redirect.cpp` | `nativeSetProcessOwner` / `nativeProcessOwner` |
| `overlay/OverlaySupport.kt` / `overlay/FloatingDockService.kt` | 悬浮窗授权与悬浮球 |
| `access/AccessibilityBridgeService.kt` | 无障碍代理服务与状态查询 |
| `app/ui/settings/SettingsScreen.kt` | 三个新入口 |

---

### 7 小结

- **进程独占**：16 个进程 + 分配表，`exclusive` 状态一路可见；native 侧能回答
  "这个进程属于谁"，共享 hook 时不再静默；
- **悬浮窗**：宿主持有 `SYSTEM_ALERT_WINDOW`，guest 的 overlay 随之可用，并配一个悬浮球做验证；
- **无障碍**：宿主代理服务 + 状态查询，边界写死在配置里（不读内容、不代点）；
- 剩余最大的一块，是"把 guest 自己的无障碍服务跑起来"——那需要无障碍注册表与事件分发，
  不属于本轮范围，已在 §3.3 中标明。

---


# 第二十六部分 让 guest 自己的无障碍服务跑起来

> 时间：2026-12-04
> 上一轮留下的最后一条"量级不同"的缺口：guest 应用自己声明的 `AccessibilityService`
> 在容器里拿不到系统绑定。本轮把它接上 —— 用**宿主代跑**的方式。

---

### 1 为什么只能"代跑"

Android 绑定无障碍服务的三个硬前提：

1. 服务在**已安装应用**的 manifest 里声明，且带 `android.permission.BIND_ACCESSIBILITY_SERVICE`；
2. 系统 `AccessibilityManagerService` 能通过 PackageManager 解析到它；
3. 用户在系统设置里启用（写入 `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES`）。

容器里的应用**不在 PackageManager 里**（这正是容器的定义），第 2 条永远不成立。
所以只有一条路：**宿主自己注册一个无障碍服务**，拿到系统事件后再转发给
容器内被实例化的 guest `AccessibilityService`。

```
系统 → 宿主 AccessibilityBridgeService（系统唯一认识的那个）
            │ onAccessibilityEvent(event)
            ▼
     AccessibilityRouter（进程内单例）
            │ 按每个 guest 自己声明的配置过滤
            ▼
     GuestAccessibilityHost
            └─ guest AccessibilityService.onAccessibilityEvent(copy)
```

---

### 2 实现

#### 2.1 识别 guest 的无障碍服务

`AccessibilityRegistry.scan(app)`：用 `PackageManager.getPackageArchiveInfo(GET_SERVICES or GET_META_DATA)`
解析归档 APK，判据只有一条 —— `ServiceInfo.permission == BIND_ACCESSIBILITY_SERVICE`。
同时取出 `meta-data android.accessibilityservice` 的资源 id（配置所在 XML）。

#### 2.2 事件过滤（纯逻辑）

`AccessibilityConfig` + `AccessibilityFilter`：

| 配置项 | 过滤规则 |
|---|---|
| `eventTypes` | 0 表示"全部"，否则按位与判断 |
| `packageNames` | 空表示全部；支持 `*`、`com.foo.*` 前缀通配、精确匹配 |

这一步很重要：一次系统事件会分发给**所有已启用**的 guest 服务，
过滤错了就是把 A 应用的事件喂给 B 应用的服务。

#### 2.3 代跑 guest 服务

`GuestAccessibilityHost`：

1. 用容器已有的 `GuestAppRuntime`（同一个 ClassLoader / Application）；
2. `clazz.newInstance()` → 反射 `AccessibilityService.attach(context, ActivityThread, className, token, application, serviceInfo)`；
3. 反射调用 `onServiceConnected()`（系统会调，这里自己调）；
4. 收到事件时在主线程投递 `AccessibilityEvent.obtain(event)` 的副本（避免事件被回收）；
5. 停止时依次 `onInterrupt()` → `onUnbind()` → `onDestroy()`。

`AccessibilityRouter`：宿主 `AccessibilityBridgeService.onAccessibilityEvent` 的唯一入口；
进程内单例，首次创建时把用户在"无障碍代理"页勾选的服务拉起来。

#### 2.4 宿主无障碍配置的变化（重要）

上一轮是"只做连通性验证"的保守配置：

```xml
android:canRetrieveWindowContent="false"
android:accessibilityEventTypes="typeWindowStateChanged"
```

本轮必须放宽，否则 guest 拿不到可用的内容：

```xml
android:accessibilityEventTypes="typeAllMask"
android:accessibilityFeedbackType="feedbackAllMask"
android:accessibilityFlags="flagDefault|flagRetrieveInteractiveWindows|flagReportViewIds|flagIncludeNotImportantViews"
android:canRetrieveWindowContent="true"
android:notificationTimeout="100"
```

隐私边界仍然保留：事件只在进程内转发给**用户显式勾选**的 guest 服务，
不落盘、不上传、不写日志内容。

---

### 3 能力边界（必须说清）

| 能力 | 代跑模式下 |
|---|---|
| `onAccessibilityEvent(event)` | ✅ 真实事件，来自系统 |
| `getServiceInfo()` | ✅ 来自 guest 自己的 XML 配置 |
| `onInterrupt()` / `onUnbind()` / `onDestroy()` | ✅ 由容器驱动 |
| `getRootInActiveWindow()` / `findAccessibilityNodeInfosByViewId()` | ⚠️ 返回 null —— 依赖系统侧的 `IAccessibilityServiceConnection`，代跑实例没有 |
| `performGlobalAction()` / `performAction()` | ⚠️ 返回 false —— 同上 |
| `getWindows()` | ⚠️ 空列表 |

结论：**监听类**无障碍应用（读屏提示、输入法增强、事件统计、焦点跟随）可以工作；
**操作类**（自动点击、节点遍历、跨应用自动化）在代跑模式下不可用。
这属于系统架构限制，不是"还没做完"。

要做真正的操作类代理，需要让 guest 的 AIDL 调用穿过宿主的
`IAccessibilityServiceConnection`（参数映射 + 回调代理），是另一个量级的工程。

---

### 4 真机验收清单

| # | 动作 | 期望 |
|---|---|---|
| 1 | 设置 → 无障碍代理 | 显示宿主服务状态；未启用时给出"去系统设置启用" |
| 2 | 在系统设置里启用宿主无障碍服务 | 回到页面状态变"已启用" |
| 3 | 安装一个带无障碍服务的 APK 进容器 | 列表出现该应用与其服务类名 |
| 4 | 勾选它 | 日志 `a11y guest 服务已启动：<cls>` |
| 5 | 在别的应用里滚动/点击 | guest 服务收到事件（它自己的 UI/日志可见） |
| 6 | 取消勾选 | 日志 `a11y guest 服务已停止`；不再收到事件 |
| 7 | 只勾选了包名白名单的服务 | 其它包的事件不会被投递（按配置过滤） |

```powershell
adb logcat -s OpenGBoxTrace | Select-String "a11y"
adb shell dumpsys accessibility | Select-String "opengbox"
```

---

### 5 已知限制

1. **节点查询与自动操作不可用**（见 §3），代跑模式只覆盖事件监听。
2. **guest 的 `accessibility-service` XML 暂按默认配置**：识别到了资源 id，但尚未解析
   （`eventTypes/packageNames` 目前取默认值 = 全部）。解析 XML 需要 `Resources.getXml`，
   下一步补上即可限定到文件里声明的范围。
3. **所有 guest 服务跑在宿主主进程**（`AccessibilityBridgeService` 所在进程），
   与 guest 自己的 `:gN` 进程不同；因此服务内依赖进程内单例的逻辑可能与它自己的 Activity 不一致。
4. **一个宿主服务 = 一份系统授权**：如果系统只绑定了宿主服务，那容器内所有 guest 服务
   共享同一份"系统可见性"，无法做到"每个 guest 独立授权"。

---

### 6 代码地图

| 文件 | 职责 |
|---|---|
| `access/AccessibilityRegistry.kt` | 扫描归档 APK 里的无障碍服务；`AccessibilityConfig`/`AccessibilityFilter`（纯逻辑） |
| `access/GuestAccessibilityHost.kt` | 代跑 guest 服务 + `AccessibilityRouter` + 设置存储 |
| `access/AccessibilityBridgeService.kt` | 宿主无障碍服务；事件转发入口 |
| `core/src/main/res/xml/opengbox_accessibility.xml` | 宿主无障碍配置（typeAllMask / canRetrieveWindowContent） |
| `app/ui/access/*` | "无障碍代理"页与 ViewModel |
| `app/ui/settings/SettingsScreen.kt` | 入口跳转 |

---

### 7 小结

- guest 的无障碍服务**能跑起来了**：事件真实、生命周期由容器驱动、按各自配置过滤；
- 但"操作类"能力受限于系统架构，代跑实例拿不到 service connection —— 这一条写在 §3，
  不是待办，而是边界；
- 下一步若要做到"操作类也能用"，需要 AIDL 级代理（把 guest 的
  `IAccessibilityServiceConnection` 调用映射到宿主的真实连接），工作量与一个模块相当。

---


# 第二十七部分 容器引擎结构对齐 GBox（R1）

> 时间：2026-12-04
> 目标：把容器引擎的**结构**做到与 GBox（`com.vlite.sdk`）一致，必要时反编译取证。
> 本轮（R1）完成：真实结构取证、组件桩族与槽位进程的 1:1 落地、索引编码对齐、路线图。

---

### 1 "一模一样"的判定标准

不是"功能差不多"，而是**逐项对齐可验证的结构要素**：

| 要素 | 判定方式 |
|---|---|
| 包结构 | `com.vlite.sdk` 的包清单在我们的引擎里有对应包 |
| 组件桩 | 族数量、每族槽位数、类名规则、基类行为一致 |
| 槽位进程 | 进程数与取模规则一致（`:vlapp01..64` ↔ `:g1..:g64`） |
| 索引编码 | `stubId = userId*100000 + idx` 可逆、语义一致 |
| manifest 声明 | activity/service/provider 的属性集（process/taskAffinity/configChanges/theme/orientation/PIP）一致 |
| 关键类职责 | 客户端 / 服务端 / 代理 / 服务 Hook 的分层职责一致 |

---

### 2 GBox 的真实结构（反编译取证）

证据来源：`.analysis/jadx/sources/com/vlite/sdk/**`（约 1000 个 Java 文件）与
`.analysis/apktool/AndroidManifest.xml`。

#### 2.1 包清单（文件数）

| 包 | 文件数 | 职责 |
|---|---|---|
| `client` | 58 | 客户端：把组件请求发给服务端 |
| `server` | 169 | 服务端：`virtualservice`(145)、`customservice`(10)、`proxy`(3) |
| `proxy` | 28 | 组件桩与系统组件代理（`ComponentProxyStubs`、`StubService`、`ResolverActivity`…） |
| `p000` | 242 | 混淆的系统服务 Hook（`j1.java` 等） |
| `reflect` | 339 | 反射桥（隐藏 API 访问） |
| `context` | 39 | Context 伪造链 |
| `utils` | 36 | 工具 |
| `application` | 22 | Application/Instrumentation 代理 |
| `compat` | 16 | 版本兼容 |
| `model` | 14 | 模型 |
| `gms` | 12 | GMS 代理 |
| `servicehook` | 10 | Binder 包装/解包、MediaSession 代理 |
| `systemservice` | 5 | 系统服务枚举 |
| `logger`/`trace`/`jni`/`annotation`/`event`/`extension`/`ad`/`openid` | 3/3/3/4/5/3/1/1 | 辅助 |

#### 2.2 组件桩（重点）

`com/vlite/sdk/proxy/ComponentProxyStubs.java`：

```java
public final class ComponentProxyStubs {
    public static final int a = 1;      // 族起始下标
    public static final int b = 100;    // 每族槽位数
    public static final class Activity01 extends com.vlite.sdk.proxy.i {}
    public static final class Activity0a extends com.vlite.sdk.proxy.i {}
    ...
}
```

- **12 族 × 100 槽 = 1200 个空壳类**；命名 `<族><两位十六进制槽号>`（`01..0f, 10..64`）；
- 12 族：`Activity`、`ActivityPortrait`、`ActivityLandscape`、`ActivityPIP`、
  `ActivityPIPPortrait`、`ActivityPIPLandscape`、`ActivityDialog`、`ActivityDialogLandscape`、
  `Service`、`ForegroundService`、`TelecomService`、`ContentProvider`；
- 基类 `i`：`abstract Activity`，`onCreate` 里 `super.onCreate` 后判断
  `com.vlite.sdk.compat.c.r()`（是否接管），**不接管就 `finishAndRemoveTask()`** ——
  也就是"桩只负责让系统真的启动一个 Activity，接管逻辑在客户端"。

#### 2.3 manifest 声明

```xml
<activity android:name="com.vlite.sdk.proxy.ComponentProxyStubs$Activity01"
    android:exported="false"
    android:process=":vlapp01"
    android:taskAffinity="com.vlite.stub.ta"
    android:configChanges="mcc|mnc|locale|touchscreen|…|fontScale"
    android:theme="@style/DefTheme" />
```

- **800 个 activity 元素**（8 个 Activity 族 × 100），每条都带
  `android:process=":vlapp01..:vlapp64"`、统一的 `taskAffinity`、超长 `configChanges`；
- 族特有的属性：`portrait/landscape` 屏向、`supportsPictureInPicture`、
  `ActivityDialog*` 用 `Theme.Dialog`；
- 另有 Service 三族与 ContentProvider 族的声明，合计 1200 个组件；
- 进程名共 **103 个**（宿主相关 + `:pushservice` + `:vlapp01..:vlapp64`）。

---

### 3 本轮落地（R1）

#### 3.1 新增 `engine/proxy` 包

```
core/src/main/java/com/tony/opengbox/core/engine/proxy/
├── ComponentProxyStubs.kt   ← 12 族 × 100 = 1200 个空壳类（生成）
├── StubComponents.kt        ← StubActivityBase / StubServiceBase / StubContentProvider / StubDispatch
└── StubRegistry.kt          ← stubId 编码、类名规则、槽位→进程
```

**`ComponentProxyStubs.kt`** 由 `tools/gen_gbox_stubs.py` 生成（**不要手改**）：

```kotlin
object ComponentProxyStubs {
    const val FAMILY_START = 1
    const val SLOT_COUNT = 100
    val FAMILIES: List<String> = listOf("Activity", …, "ContentProvider")
    class Activity01 : StubActivityBase()
    …
    class ContentProvider64 : StubContentProvider()
}
```

- 族名与顺序与 GBox 完全一致（顺序决定 `stubId` 语义，单测已锁死）；
- 槽号用两位十六进制（`0f`、`10`、`64`），与 GBox 一致。

**`StubComponents.kt`**：与 GBox 的 `i` / `StubService` / `StubContentProvider` 对应，
`StubActivityBase.onCreate` 的行为也一致 —— 不接管就 `finishAndRemoveTask()`。
接管点集中在 `StubDispatch`（对应 GBox 的 client/server 之间的接口），
本轮先留日志实现，接管逻辑随 R3 的 ActivityThread 托管改造接入。

**`StubRegistry.kt`**：对齐 GBox 的编码

```kotlin
stubId = userId * 100_000 + familyIndex * 100 + (slot - 1)
decode(stubId) = (userId, familyIndex, slot)
className(family, slot) = "…ComponentProxyStubs$<Family><hexSlot>"
processFor(slot) = ":g${((slot-1) % 64) + 1}"
```

（槽位 1 基、编码减一，保证 `stubId` 在 `[0, 100000)` 内连续且可逆，单测覆盖可逆性。）

#### 3.2 进程数与槽位数对齐

| 项 | 之前 | 现在（= GBox） |
|---|---|---|
| 槽位进程 | 16（`:g1..:g16`） | **64**（`:g1..:g64`） |
| 容器槽位 | 16 | **100**（`AppRegistry.MAX_SLOTS`） |
| 组件桩 | 16 个入口页 | **1200**（12 族 × 100） |
| manifest 组件 | 32 | **1328 处 `android:process`**、864 个 activity 元素 |

槽位进程入口页（`Slot1..64Activity`）与槽位服务（`SlotService1..64`）也由同一脚本生成。

#### 3.3 验收证据

| 项 | 结果 |
|---|---|
| `ComponentProxyStubs.kt` 类数 | **1200**（脚本统计） |
| manifest `<activity>` 元素 | **864**（1200 中的 8 个 activity 族 = 800，加上 64 个槽位入口页） |
| manifest `android:process` 属性 | **1328** |
| 构建 | `:core:compileDebugKotlin`、`:app:assembleDebug` 均通过 |
| 单测 | **148 个全绿**（新增 `StubRegistryTest` 8 个：族/槽数量、十六进制命名、类名、`stubId` 可逆、取模、反查、族序稳定） |

---

### 4 后续路线（R2 起）

| 轮次 | 内容 | 判定 |
|---|---|---|
| **R2** | `client` / `server` 分包对齐：把现有 `runtime` 里的类按 GBox 分层归位（`client`=请求侧、`server`=服务侧、`servicehook`=Binder 包装、`context`=Context 伪造、`reflect`=隐藏 API 桥） | 包结构与 §2.1 一一对应 |
| **R3** | **ActivityThread 托管**：桩 Activity 被系统启动后，在 `LaunchActivityItem`/`Instrumentation` 处把类替换为 guest 的 Activity（GBox 的接管方式） | `onActivityResult` / `launchMode` / 状态恢复可用 |
| **R4** | Service/Provider 接管：`StubService`/`StubContentProvider` → 容器服务端；跨进程走既有 Broker | guest Service 由系统绑定，Binder 身份正确 |
| **R5** | 系统服务 Hook 目录对齐：按 `p000`/`systemservice` 的清单补 Hook（PM/AM/AppOps/User/Location…） | 与 GBox 的 97 个 Hook 逐项对照表 |
| **R6** | `gms/proxy` 分层：把现有的完整性/账号/broker 代码收进 `engine/gms/proxy`，与 GBox 的 `gms/*` 一一对应 | 目录对照 + 单测保持全绿 |

每轮都执行同一套验收：**结构对照表 + 构建 + 单测 + （有真机时）真机项**。

---

### 5 本轮改动清单

| 文件 | 变更 |
|---|---|
| `core/src/main/java/com/tony/opengbox/core/engine/proxy/ComponentProxyStubs.kt` | 新增（生成）：1200 个组件桩 |
| `core/src/main/java/com/tony/opengbox/core/engine/proxy/StubComponents.kt` | 新增：桩基类 + `StubDispatch`（client/server 接口点） |
| `core/src/main/java/com/tony/opengbox/core/engine/proxy/StubRegistry.kt` | 新增：`stubId` / 类名 / 进程编码 |
| `core/src/main/java/com/tony/opengbox/core/runtime/SlotActivities.kt` | 重新生成：`Slot1..64Activity` |
| `core/src/main/java/com/tony/opengbox/core/runtime/crossproc/SlotServices.kt` | 重新生成：`SlotService1..64` |
| `core/src/main/AndroidManifest.xml` | 重新生成：64 进程 + 1200 组件桩声明 |
| `core/.../SlotProcesses.kt` | `COUNT = 64` |
| `core/.../AppRegistry.kt` | `MAX_SLOTS = 100` |
| `tools/gen_gbox_stubs.py` | 新增：结构生成器（可重跑，保证一致性） |
| `core/src/test/.../StubRegistryTest.kt` | 新增 8 个单测 |

---

### 6 小结

- GBox 的"1200 个组件桩 + 64 个槽位进程 + `stubId` 编码"已在我们的引擎里**逐项落地**，
  并且是**生成**的（脚本可重跑，不会手改漂移）；
- 桩基类的行为（不接管就 `finishAndRemoveTask`）与接管点（`StubDispatch`）也与 GBox 对齐；
- 真正让桩"接管" guest 组件的那一步（ActivityThread 托管）在 R3，属于下一轮工作，
  本轮只做结构，不改变现有运行路径（旧的 `ProxyActivity` 仍在用，功能不回退）。

---


# 第二十八部分 容器引擎结构对齐 GBox（R2）

> 时间：2026-12-04
> R1 完成了"组件桩 + 槽位进程"的结构落地；R2 做**包分层**：把我们的实现按
> GBox `com.vlite.sdk` 的分层重新归位，并用脚本保证可重跑、引用不漂移。

---

### 1 GBox 的分层与我们的目标包

| GBox 包（反编译取证） | 文件数 | 职责 | 我们的目标包 |
|---|---|---|---|
| `client` | 58 | guest 侧：把组件请求发给服务端 | `engine/client`（R3-R4） |
| `server` | 169 | 服务端：virtualservice / customservice / proxy | `engine/server/*`（R3-R4） |
| `proxy` | 28 | 组件桩、系统组件代理 | `engine/proxy`（**R1 已完成**） |
| `reflect` | 339 | 隐藏 API 反射桥 | `engine/reflect`（**R2 完成**） |
| `systemservice` | 5 | 系统服务 Hook 入口 | `engine/systemservice`（**R2 开始**） |
| `servicehook` | 10 | Binder 包装/解包 | `engine/servicehook`（**R2 开始**） |
| `context` | 39 | Context 伪造链 | `engine/context`（R4） |
| `application` | 22 | Application/Instrumentation 代理 | `engine/application`（R3） |
| `gms` | 12 | GMS 代理 | `engine/gms`（R6） |
| `compat` | 16 | 版本兼容 | `engine/compat`（R6） |
| `p000` | 242 | 混淆的 Hook 实现 | `engine/systemservice` 内部（R5） |
| `jni` / `logger` / `trace` / `utils` / `model` | 3/3/3/36/14 | 支撑 | 同名对齐（R6） |

---

### 2 本轮完成的搬迁

| 文件 | 从 | 到 | 对应 GBox |
|---|---|---|---|
| `HiddenApi.kt`（`HiddenApi` + `FrameworkProxy`） | `hook/` | **`engine/reflect/`** | `com.vlite.sdk.reflect`（339 个类的反射桥） |
| `GuestIntentRouter.kt`（`IntentSpec`/`IntentRoute`/`GuestIntentRouter`） | `hook/` | **`engine/systemservice/`** | `com.vlite.sdk.systemservice`（AM 路由） |
| `BinderTap.kt` | `hook/` | **`engine/servicehook/`** | `com.vlite.sdk.servicehook`（Binder 包装） |

`hook/AmHook.kt` 暂留原包：它是"系统服务 Hook 的入口"，在 R3 与 ActivityThread
托管改造一起搬进 `engine/systemservice`，避免这一轮同时改动行为。

搬迁后 `hook/` 目录只剩 `AmHook.kt`，其余都已按 GBox 分层归位。

---

### 3 搬迁是怎么保证不漂移的

新增 `tools/align_engine_r2.py`，做三件事（可重跑）：

1. 移动文件并改写 `package` 声明；
2. 全库扫描 `com.tony.opengbox.core.hook.<Moved>` 这类**全限定引用**，改到新包
   （本轮命中：`ContainerEngine`、`NotificationBridge`、`AccountServiceInjector`、
   `GuestIntentRouterTest`）；
3. 给引用方补 `import com.tony.opengbox.core.engine.<layer>.*`
   （本轮命中：`AmHook`、`NotificationBridge`、`AccountServiceInjector`、
   `ContainerEngine`、`GuestIntentRouterTest`）。

脚本只做"位置"变更，不改任何逻辑 —— 因此验收方式很硬：
**148 个单测必须继续全绿 + 构建通过**。

---

### 4 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ **148 个全绿**（含 `StubRegistryTest`、`GuestIntentRouterTest` 等） |
| `:app:assembleDebug` | ✅ |
| 目录结构 | `engine/{proxy,reflect,systemservice,servicehook}` 四个 GBox 对应包就位 |
| `hook/` 残留 | 仅 `AmHook.kt`（R3 搬迁） |

---

### 5 R3 起的计划（不变）

| 轮次 | 内容 |
|---|---|
| R3 | `engine/client` + `engine/server/virtualservice` 分包；`AmHook` 归位；**ActivityThread 托管**（桩 → guest Activity 替换） |
| R4 | Service/Provider 接管进 `engine/server`；`engine/context`（Context 伪造链）归位 |
| R5 | `engine/systemservice` 补 Hook 清单（对照 `p000` 的 97 个） |
| R6 | `engine/gms/proxy`（完整性/账号/broker）、`engine/compat`、`engine/utils`、`engine/trace` 归位 |

---

### 6 小结

- R2 把三个高信号的类真正搬进了 GBox 对应的包（`reflect` / `systemservice` / `servicehook`），
  并留下可重跑的搬迁脚本与"测试必须全绿"的验收口径；
- 搬迁全过程中**行为零变化**：148 个单测与构建结果与 R1 完全一致；
- 结构对齐现在是"每个 GBox 分层都有对应的落地位置"，而不是纸面对照。

---


# 第二十九部分 容器引擎结构对齐 GBox（R3）

> 时间：2026-12-04
> R3 两件事：把 guest 侧类搬进 `engine/client` 并按 GBox 分层归位 `AmHook`；
> 落地 **ActivityThread 托管**的入口（`InstrumentationProxy`），让"桩 → guest Activity"
> 的类替换机制真正存在。

---

### 1 本轮搬迁（物理移动）

| 类 | 从 | 到 | 对应 GBox |
|---|---|---|---|
| `GuestLoader` | `runtime/` | **`engine/client/`** | `com.vlite.sdk.client`（guest 侧） |
| `GuestNativeLibs` | `runtime/` | **`engine/client/`** | 同上 |
| `GuestStorage` | `runtime/` | **`engine/client/`** | 同上 |
| `DeviceEnvInjector` | `runtime/` | **`engine/client/`** | 同上 |
| `ActivityThreadCompat` | `runtime/` | **`engine/client/`** | `com.vlite.sdk.application`（ActivityThread 桥） |
| `AmHook` | `hook/` | **`engine/systemservice/`** | `com.vlite.sdk.systemservice` |

搬迁仍由脚本 `tools/align_engine_r3.py` 完成（改 `package`、修全限定引用、
补 `import ...engine.client.*` / `...engine.systemservice.*`），**行为零变化**。

搬迁后 `hook/` 目录**已清空**（`AmHook` 是最后一员）。

---

### 2 ActivityThread 托管：把"桩 → guest"的入口做出来

#### 2.1 GBox 的做法（反编译取证）

`com.vlite.sdk.application`（22 个类）里的 `InstrumentationProxy`：
桩 Activity 被 AMS 拉起时，`ActivityThread` 调
`Instrumentation.newActivity(classLoader, stubClassName, intent)`，
它在这里把类名换成 guest 真正的 Activity 类并改用 guest 的 ClassLoader。
这样 guest 的 Activity 是**系统创建**的 —— `mToken` 真实、任务栈真实、`onActivityResult` 可用。

#### 2.2 我们的实现

```
core/src/main/java/com/tony/opengbox/core/engine/application/
├── LaunchClassResolver.kt   ← 纯逻辑：桩类名 + intent extras → guest 类名
└── InstrumentationProxy.kt  ← Instrumentation 代理 + ActivityThreadHook（安装器）
```

**`LaunchClassResolver`（纯逻辑，可单测）**

```kotlin
resolve(stubClassName, intent) → guestClassName?   // 只认 ComponentProxyStubs$* 这样的桩
guestPackage(intent)          → String?            // 换 ClassLoader 用
isStub(className)             → Boolean
```

**`InstrumentationProxy`**

| 关注点 | 处理 |
|---|---|
| 安装 | `ActivityThreadHook.install(context)`：反射读 `ActivityThread.mInstrumentation`，换成代理（幂等） |
| 状态 | 构造时把原对象的 `mThread` / `mInstrContext` / `mAppContext` / `mComponent` 复制到自身 —— 否则继承来的隐藏方法（`execStartActivity` 等）会 NPE |
| 类替换 | `newActivity` 里用 `LaunchClassResolver` 判断；命中则用 `GuestAppRuntime` 的 guest ClassLoader 加载并 `base.newActivity(...)` |
| 生命周期 | `callActivityOnCreate/Start/Resume/Pause/Stop/Destroy/Restart/SaveInstanceState/RestoreInstanceState/NewIntent/UserLeaving` 全部**显式转发**给原对象 |
| 失败 | 任何一步失败都退回 `base.newActivity(...)`，并打日志（不因容器问题让宿主崩） |

#### 2.3 为什么默认不自动安装

`InstrumentationProxy` 的语义替换风险很高（生命周期、令牌、任务栈都依赖它），
没有真机回归前不应默认开启。因此本轮只交付：
- **机制**（可安装、可回退）；
- **纯逻辑**（类名解析，已单测）；
- 安装点留给 R4：由 `Application.onCreate` / `ContainerEngine` 按开关调用，
  并配合真机验证（`onActivityResult`、`launchMode`、状态恢复）。

---

### 3 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ **151 个全绿**（R2 的 148 + 新增 3 个 `LaunchClassResolverTest`） |
| `:app:assembleDebug` | ✅ |
| 搬迁引用修复 | 全限定引用 5 个文件、补 import 11 个文件，编译一次通过 |
| `engine/` 目录 | `proxy`（R1）、`reflect`、`systemservice`、`servicehook`（R2）、**`client`**、**`application`**（R3） |
| `hook/` 目录 | 已清空 |

---

### 4 结构对齐总览（R3 后）

| GBox 分层 | 我们的包 | 状态 |
|---|---|---|
| `proxy`（28） | `engine/proxy` | ✅ R1 |
| `reflect`（339） | `engine/reflect` | ✅ R2 |
| `systemservice`（5） | `engine/systemservice` | 🟡 R2-R3（路由 + AmHook；通知/账号待搬） |
| `servicehook`（10） | `engine/servicehook` | 🟡 R2（BinderTap；BinderBridge 待搬） |
| `client`（58） | `engine/client` | 🟡 R3（loader/nativeLibs/storage/deviceEnv 已搬） |
| `application`（22） | `engine/application` | 🟡 R3（Instrumentation 代理 + 托管入口） |
| `server`（169） | `runtime/`（待拆） | ⬜ R4 |
| `context`（39） | `runtime/GuestContext`、`gmscompat` | ⬜ R4 |
| `gms`（12）、`compat`（16） | `integrity/*`、`gms/*` | ⬜ R6 |

---

### 5 R4 计划

1. `engine/server/{virtualservice,customservice,proxy}` 拆分：`GuestActivityHost`、`GuestServiceHost`、
   `GuestProviderHost`、`crossproc/*` 归位；
2. `engine/context`：`GuestContext`、`GuestPackageManager` 归位；
3. **打开 ActivityThread 托管开关**并做真机验证（`onActivityResult` / `launchMode` / 状态恢复），
   验证不过则保持默认关闭；
4. `engine/servicehook` 补齐 `BinderBridge`（身份改写/转发）。

---

### 6 小结

- R3 把"guest 侧"从 `runtime` 里拆了出来，并把 `hook/` 彻底搬空；
- 更重要的是：**ActivityThread 托管不再是纸上方案** —— `InstrumentationProxy` +
  `ActivityThreadHook` + `LaunchClassResolver` 已经就位，只差开关与真机验证；
- 151 个单测与构建结果与 R2 对齐，搬迁没有引入任何行为变化。

---


# 第三十部分 容器引擎结构对齐 GBox（R4）

> 时间：2026-12-04
> R4 把"宿主侧服务端"、"Context 伪造链"、"Binder 包装"三块按 GBox 的分层搬到位。
> 至此 7 个 GBox 分层里已有 6 个在我们这里有真实落点。

---

### 1 本轮搬迁（物理移动）

| 类 | 从 | 到 | 对应 GBox |
|---|---|---|---|
| `GuestActivityHost` | `runtime/` | **`engine/server/virtualservice/`** | `com.vlite.sdk.server.virtualservice`（145 类） |
| `GuestServiceHost` | `runtime/` | **`engine/server/virtualservice/`** | 同上 |
| `GuestProviderHost` | `runtime/` | **`engine/server/virtualservice/`** | 同上 |
| `GuestContext` | `runtime/` | **`engine/context/`** | `com.vlite.sdk.context`（39 类） |
| `BinderBridge`（`IdentityScope`/`ParcelPatch`/`RewritingBinder`/`IntegrityForwarder`） | `integrity/` | **`engine/servicehook/`** | `com.vlite.sdk.servicehook`（10 类） |

搬迁脚本：`tools/align_engine_r4.py`（移动 + 改 package + 修全限定引用 + 补 import）。
本轮补 import 的方式与 R3 略有不同：搬迁文件自身还需要引用**留在原包**的类型
（`GuestAppRuntime`、`Runtime/GuestAppInstance` 等），所以对 5 个搬迁文件追加了
`import com.tony.opengbox.core.runtime.*` / `engine.client.*` / `integrity.*` 等星号导入。

---

### 2 当前结构（R4 后）

```
core/.../engine/
├── proxy/                  R1  1200 组件桩 + StubRegistry（GBox proxy 28）
├── reflect/                R2  HiddenApi/FrameworkProxy（GBox reflect 339）
├── systemservice/          R2-R3 GuestIntentRouter、AmHook（GBox systemservice 5）
├── servicehook/            R2-R4 BinderTap、BinderBridge（GBox servicehook 10）
├── client/                 R3  GuestLoader/GuestNativeLibs/GuestStorage/DeviceEnvInjector/ActivityThreadCompat（GBox client 58）
├── application/            R3  LaunchClassResolver、InstrumentationProxy（GBox application 22）
├── server/virtualservice/  R4  GuestActivityHost/GuestServiceHost/GuestProviderHost（GBox server 169）
└── context/                R4  GuestContext（GBox context 39）
```

`runtime/` 里还剩的是**尚未归类**的部分（R5 处理）：

| 文件 | 计划归位 |
|---|---|
| `ProxyActivity`、`SlotActivities`、`SlotProcesses`、`ProcessSlotStore`、`ContainerRuntime` | `engine/proxy` |
| `GuestAppInstance`（含 `GuestAppRuntime`） | `engine/client` |
| `NativeIo`、`GuestPathRules` | `engine/jni` |
| `NotificationBridge`、`BadgePusher`、`ShortcutPublisher` | `engine/systemservice` |
| `crossproc/*`（Protocol/Agent/SlotServices/Broker/Client/DeathWatch） | `engine/servicehook` |

注：`crossproc/SlotServices` 的类名写在 **manifest** 里（`.runtime.crossproc.SlotServiceN`），
搬家需要同时重跑 `tools/gen_gbox_stubs.py`，因此放到 R5 一起做。

---

### 3 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ **151 个全绿**（与 R3 完全一致） |
| `:app:assembleDebug` | ✅ |
| 搬迁引用修复 | 全限定引用 3 个文件、补 import 9 + 5 个文件 |
| `engine/` 分层 | 8 个目录（proxy / reflect / systemservice / servicehook / client / application / server/virtualservice / context） |

---

### 4 GBox 分层覆盖度

| GBox 分层 | 文件数 | 我们的落点 | 覆盖 |
|---|---|---|---|
| `proxy` | 28 | `engine/proxy` | ✅ |
| `reflect` | 339 | `engine/reflect` | ✅ |
| `systemservice` | 5 | `engine/systemservice` | 🟡（通知/账号待搬） |
| `servicehook` | 10 | `engine/servicehook` | 🟡（crossproc 待搬） |
| `client` | 58 | `engine/client` | 🟡（GuestAppInstance 待搬） |
| `application` | 22 | `engine/application` | 🟡（仅托管入口） |
| `server` | 169 | `engine/server/virtualservice` | 🟡（三个 Host 已到位） |
| `context` | 39 | `engine/context` | 🟡（GuestContext；PM 应答层待搬） |
| `gms` / `compat` / `p000` / `utils` / `trace` | 12/16/242/36/3 | — | ⬜ R5-R6 |

---

### 5 R5 计划

1. `runtime/` 剩余文件全部归位（见 §2 表格），并重跑 `gen_gbox_stubs.py` 同步 manifest；
2. `gmscompat/GuestPackageManager` → `engine/context`（GBox 的 PM 伪造链）；
3. `engine/jni`：`NativeIo` + `GuestPathRules`；
4. 打开 ActivityThread 托管开关 + 真机验证（R3 遗留）。

---

### 6 小结

- R4 之后，GBox 的 8 个核心分层在我们这里**都有真实目录与真实类**；
- 仍然"留白"的是 `gms`/`compat`/`p000`/`utils`/`trace` 与 `runtime/` 的残余文件，属于 R5-R6；
- 151 个单测与构建结果和前几轮完全一致 —— 结构在变，行为没变。

---


# 第三十一部分 容器引擎结构对齐 GBox（R5）

> 时间：2026-12-04
> R5 把 `runtime/` 里的**最后 15 个文件**全部搬进 `engine/*`，`runtime/` 与 `hook/`
> 两个历史目录被删除。至此引擎实现**全部**位于 GBox 对应的分层目录里。

---

### 1 本轮搬迁

| 类 | 到 | 对应 GBox |
|---|---|---|
| `ProxyActivity`、`SlotProcesses`、`ProcessSlotStore`、`ContainerRuntime`、`SlotActivities`(64 个入口页) | **`engine/proxy/`** | `com.vlite.sdk.proxy`（28） |
| `GuestAppInstance`（含 `GuestAppRuntime`） | **`engine/client/`** | `com.vlite.sdk.client`（58） |
| `NativeIo`、`GuestPathRules` | **`engine/jni/`** | `com.vlite.sdk.jni`（3） |
| `NotificationBridge`、`BadgePusher`、`ShortcutPublisher` | **`engine/systemservice/`** | `com.vlite.sdk.systemservice`（5） |
| `crossproc/*`（`CrossProcProtocol`/`ProcessAgent`/`CrossProcessBroker`+`ContainerBrokerService`/`CrossProcClient`/`DeathWatch`）+ `SlotServices`（64 个槽位服务） | **`engine/servicehook/`** | `com.vlite.sdk.servicehook`（10） |

搬迁脚本：`tools/align_engine_r5.py`（移动 + 改 package + 修全限定引用 18 个文件 + 补 import 27 个文件），
收尾脚本 `align_engine_r5_fix.py` / `align_engine_r5_fix2.py`（槽位类落位、manifest 类名更新、测试里的类名常量）。

#### manifest 同步

槽位组件类名从 `.runtime.SlotNActivity` / `.runtime.crossproc.SlotServiceN` 改为
`.engine.proxy.SlotNActivity` / `.engine.servicehook.SlotServiceN`，
由 `tools/gen_gbox_stubs.py` 重新生成（1200 个组件桩声明保持不变）。

---

### 2 当前结构（R5 后，engine 九层）

```
core/.../engine/
├── proxy/                  组件桩 1200 + 槽位入口页 64 + ProxyActivity + 槽位分配表（GBox proxy 28）
├── reflect/                HiddenApi / FrameworkProxy（GBox reflect 339）
├── systemservice/          GuestIntentRouter、AmHook、NotificationBridge、Badge、Shortcut（GBox systemservice 5）
├── servicehook/            BinderTap、BinderBridge、crossproc 全家 + 槽位服务 64（GBox servicehook 10）
├── client/                 GuestLoader/NativeLibs/Storage/DeviceEnv/ActivityThreadCompat/GuestAppInstance（GBox client 58）
├── application/            LaunchClassResolver、InstrumentationProxy（GBox application 22）
├── server/virtualservice/  GuestActivityHost / GuestServiceHost / GuestProviderHost（GBox server 169）
├── context/                GuestContext（GBox context 39）
└── jni/                    NativeIo、GuestPathRules（GBox jni 3）
```

历史目录 **`runtime/` 与 `hook/` 已删除**。

仍不在 `engine/` 下的（R6 处理）：

| 包 | 计划 |
|---|---|
| `integrity/`（策略、扫描、回调、身份、Broker 网关） | → `engine/gms/proxy` |
| `gms/`、`gmscompat/`（GmsEnvironment、GuestPackageManager、GmsResolver） | → `engine/gms`、`engine/context` |
| `access/`、`overlay/`、`push/` | → `engine/extension`（GBox 的 `extension` 3 个类） |
| `installer/`、`storage/`、`model/`、`preset/`、`store/`、`util/`、`antidetect/`、`account/` | → 保留顶层或并入 `engine/utils`（R6 决策） |

---

### 3 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ **151 个全绿** |
| `:app:assembleDebug` | ✅ |
| `engine/` 目录 | **9 个**（proxy / reflect / systemservice / servicehook / client / application / server / context / jni） |
| 组件桩 | 代码 1200 个类、manifest 1200 条声明（与 GBox 的 12 族 × 100 一致） |
| `runtime/`、`hook/` | 已删除（0 文件） |

---

### 4 R6 计划

1. `integrity/*` → `engine/gms/proxy`（GBox `gms` 12 个类：完整性/账号/broker 都在这一层）；
2. `gmscompat/GuestPackageManager` + `GmsResolver` → `engine/context` / `engine/gms`；
3. `access` / `overlay` / `push` → `engine/extension`；
4. 顶层 `installer`/`storage`/`model`/`preset`/`store`/`util`/`antidetect`/`account` 与 GBox 的
   `utils`(36)/`model`(14)/`logger`(3)/`trace`(3) 对齐（保留或归并，形成最终对照表）；
5. 打开 ActivityThread 托管开关 + 真机验证（R3 遗留，需要设备）。

---

### 5 小结

- R5 之后，"我们自己的实现在哪"这个问题有了唯一答案：**`engine/` 下按 GBox 分层**；
- 结构变化很大（15 个文件 + 128 个槽位类 + manifest 类名），但**行为零变化**：
  151 个单测与构建结果与前几轮完全一致；
- 剩下的是把周边包（GMS/扩展/工具）也并入同一套分层，属于 R6。

---


# 第三十二部分 容器引擎结构对齐 GBox（R6）

> 时间：2026-12-04
> R6 把最后 9 个顶层包并入 `engine/*`。至此**容器引擎的全部实现都在 `engine/` 下，
> 且每个包都能对到 GBox `com.vlite.sdk` 的一个具体包**。
> 顶层只剩 5 个"宿主业务"包（与 GBox 宿主 app 对应，不属于容器引擎）。

---

### 1 本轮搬迁（28 个文件）

| 旧包 | 新包 | 对应 GBox |
|---|---|---|
| `integrity/` | **`engine/gms/proxy/`** | `com.vlite.sdk.gms`（12，完整性/账号/broker） |
| `gmscompat/` | **`engine/gms/compat/`** | `com.vlite.sdk.compat`（16） |
| `gms/` | **`engine/gms/`** | `com.vlite.sdk.gms` |
| `access/` | **`engine/extension/access/`** | `com.vlite.sdk.extension`（3） |
| `overlay/` | **`engine/extension/overlay/`** | 同上 |
| `push/` | **`engine/extension/push/`** | 同上 |
| `util/` | **`engine/utils/`** | `com.vlite.sdk.utils`（36） |
| `model/` | **`engine/model/`** | `com.vlite.sdk.model`（14） |
| `antidetect/` | **`engine/utils/antidetect/`** | `com.vlite.sdk.utils`（反检测开关属工具层） |

脚本 `tools/align_engine_r6.py`：按**包前缀映射**移动文件（含 `.java`）、改 `package`、
并统一改写全库的 `import` 与全限定引用（50 个文件）。收尾脚本 `align_engine_r6_fix.py`
修掉 R4/R5 遗留的 `import ...core.runtime.*`（4 个文件）。

---

### 2 最终包对照表（GBox ↔ 我们）

| GBox `com.vlite.sdk.*` | 文件数 | 我们的包 | 文件数 |
|---|---|---|---|
| `proxy` | 28 | `engine/proxy` | 4 + 1200 桩类（1 文件） |
| `reflect` | 339 | `engine/reflect` | 1 |
| `systemservice` | 5 | `engine/systemservice` | 6 |
| `servicehook` | 10 | `engine/servicehook` | 7 + 64 槽位服务 |
| `client` | 58 | `engine/client` | 6 |
| `application` | 22 | `engine/application` | 2 |
| `server` | 169 | `engine/server/virtualservice` | 3 |
| `context` | 39 | `engine/context` | 1 |
| `jni` | 3 | `engine/jni` | 2 |
| `gms` | 12 | `engine/gms` + `engine/gms/proxy` | 2 + 9 |
| `compat` | 16 | `engine/gms/compat` | 3 |
| `extension` | 3 | `engine/extension/{access,overlay,push}` | 6 |
| `utils` | 36 | `engine/utils`（含 `antidetect`） | 2 + 2 |
| `model` | 14 | `engine/model` | 3 |
| `p000`（混淆 Hook 实现，242） | 242 | `engine/systemservice` 内实现（未拆分） | — |

**保留在顶层（不是容器引擎，对应 GBox 宿主 app 的包）**：

| 我们的顶层包 | 对应 GBox 宿主 |
|---|---|
| `installer/` | `com.gbox.android.installer` |
| `storage/` | `com.gbox.android.core`（数据/登记表） |
| `preset/` | `com.gbox.android.core`（预置包管理） |
| `store/` | `com.gbox.android.api`（商店管线） |
| `account/` | `com.gbox.android.accounts`（账号桥） |

理由：这五个包是"宿主业务"（装包、登记、预置、商店、账号），在 GBox 里位于
`com.gbox.android.*` 而不是 `com.vlite.sdk.*`；把它们留在顶层**正是结构对齐**的结果，
而不是遗漏。

---

### 3 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` / `:app:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ **151 个全绿** |
| `:app:assembleDebug` | ✅ |
| `engine/` 目录 | **13 个**：proxy、reflect、systemservice、servicehook、client、application、server、context、jni、gms、extension、utils、model |
| `engine/` 文件数 | **64**（+ 生成的 1200 桩类与 128 个槽位组件） |
| 顶层剩余 | 5 个宿主业务包（见 §2 说明） |

---

### 4 这六轮做了什么（汇总）

| 轮次 | 内容 | 结果 |
|---|---|---|
| R1 | 结构取证 + 1200 组件桩 + 64 槽位进程 + `stubId` 编码 | 结构骨架与 GBox 一致 |
| R2 | `reflect` / `systemservice` / `servicehook` 归位 | 三层落地 |
| R3 | `client` 分层 + `hook/` 清空 + ActivityThread 托管入口 | 托管机制就位 |
| R4 | `server/virtualservice`、`context`、`servicehook` 补全 | 三块归位 |
| R5 | `runtime/` 清零、`engine` 九层成型、manifest 类名同步 | 历史目录删除 |
| R6 | 顶层 9 包收编 + 最终对照表 | 引擎全部在 `engine/` 下 |

行为始终未变：**151 个单测从 R1 到 R6 一直全绿**，构建一路通过。

---

### 5 与"一模一样"的差距（剩余项）

| 项 | 说明 |
|---|---|
| 类数量级 | GBox 约 1000 个手写类（`reflect` 339、`p000` 242…），我们 64 个文件 + 生成类；**结构对齐 ≠ 实现等量** |
| `p000` 的 97 个 Hook | 我们只实现了 AM/account/notification/broker 等 4 处；R7 起按清单补 |
| ActivityThread 托管 | 机制就位（`InstrumentationProxy`），**开关未打开**，需真机验证 |
| 组件接管语义 | 桩已存在，但"桩 → guest"的完整生命周期（`onActivityResult`/`launchMode`/状态恢复）仍需真机验证 |
| GBox 私有实现 | `com.vlite.sdk.ad`/`openid`/`logger`/`trace` 等辅助包尚未建立对应物（非核心） |

---

### 6 R7 计划

1. **打开 ActivityThread 托管开关**并验证（需要真机；无设备则先做开关 + 回退策略 + 文档）；
2. 按 `p000`/`systemservice` 清单补系统服务 Hook（PM/AppOps/User/Location…），每补一个加一条对照；
3. `engine/logger`、`engine/trace` 两个辅助包补齐（与 GBox 的 3 + 3 个类对应）；
4. 维护"GBox 类 → 我们的类"细粒度对照表（按包逐条），作为结构一致的长期判据。

---

### 7 小结

六轮下来，**容器引擎的包结构已经与 GBox 的 `com.vlite.sdk` 一一对应**：
13 个 engine 子包、1200 组件桩、64 槽位进程、`stubId` 编码、manifest 声明方式全部对齐；
宿主业务包按 GBox 的真实归属留在顶层。剩下的差异是**实现体量**（类数量级、Hook 覆盖面）
与**真机验证**（托管开关），属于 R7 起的持续工作。

---


# 第三十三部分 容器引擎结构对齐 GBox（R7）

> 时间：2026-12-04
> R7 补齐 GBox 的四个辅助包。至此，GBox `com.vlite.sdk` 的**全部 20 个包**
> 在我们这里都有对应包（`ad`/`openid` 为商业特化，明确不建）。

---

### 1 本轮新增/搬迁

| GBox 包（文件数） | 我们的包 | 内容 |
|---|---|---|
| `logger`（3） | **`engine/logger`** | `Logger`：统一 tag（`OpenGBoxTrace`）、级别阈值、可替换 sink |
| `event`（5） | **`engine/event`** | `EngineEvent`（5 种桩/生命周期事件）+ `EngineEventBus`（按名/全局订阅、异常隔离） |
| `trace`（3） | **`engine/trace`** | `BinderTrace.kt` 从 `engine/gms/proxy` 迁入（`TraceSink`/`TraceSettings`/`TracingBinder`/`TracingConnection`） |
| `annotation`（4） | **`engine/annotation`** | `@StubComponent`、`@EngineInternal`、`@GuestClass`、`@ContainerDriven` |

**桩层不再直接耦合业务**：`StubDispatch.onStubActivityCreated` / `onStubServiceBind`
现在会向 `EngineEventBus` 发布 `StubActivityCreated` / `StubServiceBound` 事件，
这正是 GBox `com.vlite.sdk.event` 那一层的职责。

---

### 2 GBox 20 个包的对齐状态

| GBox 包 | 我们 | 状态 |
|---|---|---|
| `proxy`(28) | `engine/proxy` | ✅ |
| `reflect`(339) | `engine/reflect` | ✅ |
| `systemservice`(5) | `engine/systemservice` | ✅ |
| `servicehook`(10) | `engine/servicehook` | ✅ |
| `client`(58) | `engine/client` | ✅ |
| `application`(22) | `engine/application` | ✅ |
| `server`(169) | `engine/server/virtualservice` | ✅ |
| `context`(39) | `engine/context` | ✅ |
| `jni`(3) | `engine/jni` | ✅ |
| `gms`(12) | `engine/gms` + `engine/gms/proxy` | ✅ |
| `compat`(16) | `engine/gms/compat` | ✅ |
| `extension`(3) | `engine/extension/{access,overlay,push}` | ✅ |
| `utils`(36) | `engine/utils`（含 `antidetect`） | ✅ |
| `model`(14) | `engine/model` | ✅ |
| `logger`(3) | `engine/logger` | ✅ **R7** |
| `event`(5) | `engine/event` | ✅ **R7** |
| `trace`(3) | `engine/trace` | ✅ **R7** |
| `annotation`(4) | `engine/annotation` | ✅ **R7** |
| `ad`(1) | — | ⛔ 商业广告，本项目不做（写进文档而非建空包） |
| `openid`(1) | — | ⛔ OPPO HeyTap 账号桥，设备特化，未实现 |
| `p000`(242) | `engine/systemservice` 内实现 | 🟡 见下 |

`p000` 是混淆目录（97 个系统服务 Hook 的实现），GBox 用混淆包名承载；
我们的对应实现放在 `engine/systemservice`（具名类），**结构承接点是同一个**，
但 Hook 数量目前是 4 处 vs GBox 97 处——这是 R8 起的持续补齐工作。

---

### 3 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` / `:app:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ **158 个全绿**（新增 7 个：日志阈值/级别序/tag、事件按名订阅/全局订阅/异常隔离/退订） |
| `:app:assembleDebug` | ✅ |
| `engine/` 目录数 | **17**（proxy、reflect、systemservice、servicehook、client、application、server、context、jni、gms、extension、utils、model、**logger**、**event**、**trace**、**annotation**） |

---

### 4 R8 计划

1. 把引擎内散落的 `android.util.Log.i("OpenGBoxTrace", …)` 统一收敛到 `Logger`（结构一致性 + 可降级）；
2. 按 `p000` 清单补系统服务 Hook：`IPackageManager`、`IAppOpsService`、`IUserManager`、`ILocationManager` 等，
   每补一个就在对照表加一行；
3. 打开 ActivityThread 托管开关（需要真机）。

---

### 5 小结

- R7 之后 GBox 的 **20 个包全部有对应**（`ad`/`openid` 明确标注为不做的商业/设备特化项）；
- 新增的 logger/event/trace/annotation 不是"占位包"：事件总线已接进桩层，
  日志有统一入口与可替换 sink，trace 包承接了真实的 Binder 抓包；
- 158 个单测全绿，构建通过 —— 结构继续对齐，行为继续不变。

---


# 第三十四部分 容器引擎结构对齐 GBox（R8）

> 时间：2026-12-04
> R8 做两件事：把引擎内日志统一到 `engine/logger`；把 GBox `p000` 的服务名清单
> 固化成 `SystemServiceHooks` 登记表（已实现/缺失一目了然），作为后续补齐的验收凭证。

---

### 1 日志收敛

`android.util.Log.x("OpenGBoxTrace", …)` → `Logger.x(…)`，涉及 8 个文件：

| 文件 | 层 |
|---|---|
| `engine/proxy/ProxyActivity.kt` | proxy |
| `engine/application/InstrumentationProxy.kt` | application |
| `engine/servicehook/ContainerBrokerService.kt`、`SlotServices.kt` | servicehook |
| `engine/gms/proxy/IntegrityBindInterceptor.kt` | gms |
| `engine/extension/access/*`、`extension/overlay/FloatingDockService.kt` | extension |

收益：统一 tag、统一级别阈值（release 可整体降级）、可替换 sink（真机抓协议时可写文件），
且不再有"有的地方用 Log、有的地方用 Logger"的双轨。

脚本 `tools/align_engine_r8.py`：正则替换 + 自动补 `import …engine.logger.Logger`（可重跑）。

---

### 2 系统服务 Hook 登记表（`SystemServiceHooks`）

**证据**（`.analysis/jadx/.../com/vlite/sdk/p000` 反编译结果，直接出现的服务名字符串）：
`activity`、`package`、`user`、`location`、`notification`、`telephony`。

| 服务 | GBox | 我们（R8 时点） | 状态 |
|---|---|---|---|
| `activity` | Hook | `engine/systemservice/AmHook`（AM/ATMS 代理 + 槽位路由） | ✅ 已实现 |
| `notification` | Hook | `engine/systemservice/NotificationBridge`（BinderTap + 重发） | ✅ 已实现 |
| `package` | Hook | 自建 `GuestPackageManager`（应答层，不在服务层） | ⬜ 缺服务层 Hook |
| `user` | Hook | — | ⬜ 缺 |
| `location` | Hook | — | ⬜ 缺 |
| `telephony` | Hook | — | ⬜ 缺 |
| （`account`） | `accounts` 服务 | `engine/gms` 的账号注入 | ✅ 已实现（不在 p000 名单内但等价） |
| （GMS broker） | `gms/proxy` | `engine/gms/BrokerGateway` | ✅ 已实现 |

覆盖率：**2/6**（p000 名单口径），加上 account/broker 共 4 处已接管。

`SystemServiceHooks` 提供：`ENTRIES`、`implemented()`、`missing()`、`coverage()`、`summary()`，
设置页/日志可直接引用；单测锁定"GBox 名单必须条条有记录"。

---

### 3 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` / `:app:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ **163 个全绿**（新增 5 个：名单完整性、已实现项有归属、缺失项占位、覆盖率一致、摘要含全部服务名） |
| `:app:assembleDebug` | ✅ |
| 日志双轨 | 已消除（engine 内 8 个文件统一到 `Logger`） |

---

### 4 R9 计划

1. 实现 `package` 服务的**观察层 Hook**（`BinderTap` 转发 + 计数 + 预留改写点）：
   风险最低、能立刻验证"服务层拦截"通路；语义改写仍留给 `GuestPackageManager`；
2. 继续 `user` / `location` / `telephony`（按同模式：先转发观察，再逐步加语义）；
3. 每补一个服务，`SystemServiceHooks.ENTRIES` 的 status 与 `coverage()` 同步更新（单测会盯）；
4. 打开 ActivityThread 托管开关（需要真机）。

---

### 5 小结

- 引擎现在**只有一套日志**（`Logger`），结构上不再有旁路；
- GBox 的 Hook 清单第一次被**固化成代码内的登记表**，覆盖率 2/6 明确可见，
  后续每轮补齐都能在单测里体现；
- 163 个单测全绿，构建通过。

---


# 第三十五部分 容器引擎结构对齐 GBox（R9）

> 时间：2026-12-04
> R9 把 GBox `p000` 名单里尚未语义化的四个服务（`package`/`user`/`location`/`telephony`）
> 挂上**观察层**：转发 + 计数 + 预留改写点。覆盖率从 2/6 变成 6/6（语义实现 2、观察层 4）。

---

### 1 为什么先做观察层而不是直接改写

GBox 在 `p000` 里对这些服务做语义改写（伪造 PM 应答、位置、telephony 信息）。
我们分两步走：

1. **观察层**（本轮）：把真实 binder 包一层 `BinderTap`，原样转发 + 计数 + 日志；
2. **语义层**（后续）：只有当日志证明某服务真被高频调用、且需要伪造时，才加 handler。

理由很实际：语义改写出错的表现是"某个系统 API 静默失效"，没有计数与日志几乎无法定位。

**关键实现细节**：`BinderTap` 新增 `descriptor = null` 语义 —— 描述符直接透传真实 binder 的
`getInterfaceDescriptor()`，因此客户端 `asInterface()` 的描述符校验不会失败。这是观察层"零风险"的前提。

---

### 2 实现

| 组件 | 位置 | 职责 |
|---|---|---|
| `SystemServiceTapInstaller` | `engine/systemservice/` | 对指定服务挂观察层：读真实 binder → `BinderTap` → 写回 `ServiceManager.sCache`；记录每服务调用计数 |
| `BinderTap`（增强） | `engine/servicehook/` | `descriptor: String?`（null = 透传）+ `observer: ((Int) -> Unit)?`（每个 transaction 计数） |
| `SystemServiceHooks`（扩展） | `engine/systemservice/` | 新增 `OBSERVE_ONLY` 状态、`observeOnly()`、`observeTargets()`、`coverageBreakdown()` |
| `ContainerEngine.installFrameworkHooks` | 顶层 | 在 AM/账号/通知之后安装观察层，结果存 `serviceTapStatus()` |

---

### 3 Hook 覆盖率（GBox `p000` 口径）

| 服务 | 状态 | 归属 |
|---|---|---|
| `activity` | ✅ IMPLEMENTED | `AmHook` |
| `notification` | ✅ IMPLEMENTED | `NotificationBridge` |
| `package` | 🟡 OBSERVE_ONLY | `SystemServiceTapInstaller`（语义应答仍由 `GuestPackageManager`） |
| `user` | 🟡 OBSERVE_ONLY | 同上 |
| `location` | 🟡 OBSERVE_ONLY | 同上 |
| `telephony` | 🟡 OBSERVE_ONLY | 同上 |

`coverage()` = **6/6 已接管**（语义 2 + 观察 4）；`coverageBreakdown()` = `(2, 6, 6)`。

---

### 4 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` / `:app:assembleDebug` | ✅ |
| `:core:testDebugUnitTest` | ✅ **164 个全绿**（观察层目标清单 + 覆盖率拆分断言） |
| 单测锁定的契约 | `observeTargets() == [package, user, location, telephony]`；`coverageBreakdown() == (2,6,6)` |
| 计数可观测 | `serviceTapStatus()` 返回已挂服务与失败列表；每服务 `callCount()` 可查 |

---

### 5 真机验收项（下次上机）

| # | 动作 | 期望 |
|---|---|---|
| 1 | 启动任一容器应用 | 日志 `观察层已挂载：package/user/location/telephony`（能挂几个挂几个） |
| 2 | 应用调用 PM/位置/telephony | 日志出现 `<service> ← code=N`，应用功能不受影响 |
| 3 | 设置页/日志 | `system taps: 已挂 4/4（package,user,location,telephony）` |
| 4 | 失败机型 | 明确记录 `SystemServiceTap 失败：…`，而不是静默 |

---

### 6 R10 计划

1. 观察层数据回流：把 `callCount()` 汇总进设置页（哪个服务被调得最多），为"是否值得语义化"提供依据；
2. 按数据决定第一个语义化的服务（最可能是 `package` 的 `getPackageInfo` 之外的查询，如 `getInstalledPackages`）；
3. `engine/systemservice` 内按 GBox `p000` 的文件粒度建立"服务 → 实现类"细表；
4. 打开 ActivityThread 托管开关（需真机）。

---

### 7 小结

- 四个服务挂上观察层后，GBox `p000` 名单 **6/6 都有我们的实现**（2 语义 + 4 观察）；
- 观察层是**零语义风险**的（描述符透传 + 原样转发），但拿到了真实的调用计数与 code 分布；
- 164 个单测全绿，构建通过。

---


# 第三十六部分 容器引擎结构对齐 GBox（R10）

> 时间：2026-12-04
> R10 把 R9 的 Hook 覆盖率与观察层状态**摆到界面上**：设置页新增"系统服务 Hook 覆盖"一行，
> 直接显示 `activity/notification`（语义）与 `package/user/location/telephony`（观察层）的挂载结果。

---

### 1 改动

设置页新增一行（`SettingsScreen`）：

```
系统服务 Hook 覆盖
系统服务 Hook：6/6（GBox 清单：activity/package/user/location/notification/telephony）
观察层：package,user,location,telephony
```

- 数据来自 `SystemServiceHooks.summary()`（纯逻辑，单测已锁定）与
  `ContainerEngine.serviceTapStatus()`（R9 的安装结果，含失败列表）；
- 挂载发生在容器页启动时（`installFrameworkHooks`），所以首页未启动过容器应用时会显示"未挂载"——
  这是真实状态，不做假数据。

---

### 2 验收证据

| 项 | 结果 |
|---|---|
| `:app:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ 164 个全绿（沿用 R9，R10 无新逻辑） |
| 提交 | 见 git log |

---

### 3 R11 计划

1. 观察层计数回流（哪个服务被调最多）→ 决定第一个语义化服务；
2. `engine/systemservice` 建立"服务 → 实现类"细表，对齐 GBox `p000` 文件粒度；
3. 打开 ActivityThread 托管开关（需真机）。

---

### 4 小结

结构对齐之外，R10 做的是"**让对齐结果可见**"：覆盖率不再只存在于文档与单测里，
而是设置页能直接读到的运行期状态。

---


# 第三十七部分 容器引擎结构对齐 GBox（R11）

> 时间：2026-12-04
> R11 解决的是"**先动哪个服务**"这个问题：把观察层计数 + 改写风险变成可计算的排序，
> 而不是凭感觉挑一个去改写。

---

### 1 为什么需要这一步

R9 给 `package`/`user`/`location`/`telephony` 挂了观察层，但四个都不做语义改写。
下一步要做语义化时，直觉会说"`package` 最重要，先改它"——这是**危险的直觉**：
`package` 改错会让所有应用查不到包、装不上，而 `location` 改错只是定位漂移。

所以先把判断依据写成代码：

```
评分 = log2(调用次数 + 1) / 风险权重
风险权重：package/user = 4（高）、telephony = 2（中）、location = 1（低）
```

用 log 是为了避免"某服务被刷了几万次"直接压倒风险差异。

---

### 2 实现

| 组件 | 位置 | 职责 |
|---|---|---|
| `SemanticPriority`（纯逻辑） | `engine/systemservice/` | `RISK` 表、`score()`、`rank()`、`recommend()` |
| `SystemServiceTapInstaller.snapshot()` | 同上 | 观察计数快照（供排序） |
| `SystemServiceTapInstaller.recommendation()` | 同上 | 一行建议文字（设置页/日志） |

---

### 3 排序规则（单测锁定）

| 场景 | 期望结果 |
|---|---|
| 同调用次数（1000 vs 1000） | 低风险的 `location` 排在 `package` 前面 |
| 调用差距极大（1,000,000 vs 3） | 高风险的 `package` 也可以排第一 |
| 未登记服务名 | 不进候选（避免拿未知风险做决策） |
| 空数据 | 返回"暂无观察数据，无法决定语义化顺序" |
| 单调性 | 同一风险下，调用越多评分越高 |

---

### 4 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` / `:app:assembleDebug` | ✅ |
| `:core:testDebugUnitTest` | ✅ **171 个全绿**（新增 7 个：风险表覆盖、同次数比风险、大差距反转、未登记过滤、空数据提示、建议文字、单调性） |

---

### 5 R12 计划

1. 按 `recommendation()` 的输出，在真机观察一轮后决定第一个语义化服务（大概率是 `location`：风险最低、收益可验证）；
2. 语义化实现方式：`BinderTap` + handler 表（按 AIDL transaction code），只改参数/回包中的少量字段；
3. 每加一个语义 handler，`SystemServiceHooks` 的 status 从 `OBSERVE_ONLY` 升级为 `IMPLEMENTED`（单测会盯）；
4. ActivityThread 托管开关（需真机）。

---

### 6 小结

- R11 没有新增运行期行为，但把"下一步改什么"从口味问题变成了**可计算、可复核的排序**；
- 风险表本身也是 GBox `p000` 阅读的产物：改写面越大、依赖越广，权重越高；
- 171 个单测全绿，构建通过。

---


# 第三十八部分 容器引擎结构对齐 GBox（R12）

> 时间：2026-12-04
> R12 补上语义化的**最后一块前置数据**：每个系统服务被调用的 transaction code 分布。
> 有了它，"改写哪个方法"不再靠猜。

---

### 1 为什么需要直方图

R9 的观察层能回答"`package` 被调了 5 万次"，但**语义化必须落到具体 code**：
`BinderTap` 的 handler 是按 `transaction code` 挂的。
没有 code 分布就只能猜 —— 猜错的后果是改坏了别的方法（例如把 `getPackageInfo` 的
回包格式套到 `getInstalledPackages` 上），而且很难发现。

R12 之后，语义化流程变成一条可执行链：

```
观察一轮 → histogram.top("package", 5) → 拿到真实高频 code
        → 在反编译的 AIDL（I*.java 的 TRANSACTION_* 常量）里查 method 名
        → 只改那个方法的入参/回包
```

---

### 2 实现

| 组件 | 位置 | 职责 |
|---|---|---|
| `CodeHistogram`（纯逻辑） | `engine/systemservice/` | `record(service, code)`、`total()`、`codeCount()`、`top(n)`（频次降序、同频按 code 升序）、`snapshot()`、`summary()` |
| `SystemServiceTapInstaller` | 同上 | 观察回调里同时喂计数与直方图；新增 `codeHistogram()`、`topCodes(service)` |

---

### 3 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` / `:app:assembleDebug` | ✅ |
| `:core:testDebugUnitTest` | ✅ **177 个全绿**（新增 6 个：总数/code 数、高频降序、同频稳定、未知服务、快照与摘要、清空归零） |

单测锁定的排序规则：**频次降序、同频按 code 升序** —— 保证同样的观察数据在两次运行里
给出同样的"第一候选"，否则语义化决策会抖动。

---

### 4 R13 计划

1. 真机观察一轮，用 `topCodes("package")` / `topCodes("location")` 取真实 code；
2. 对照反编译的 `I*.java` 常量表把 code 映射到方法名，落成 `SemanticHandler` 表；
3. 第一个语义 handler 建议做 `location`（风险最低），把 `getLastLocation` 类调用改写成
   容器伪造的位置；
4. 每加一个 handler，`SystemServiceHooks` 从 `OBSERVE_ONLY` 升 `IMPLEMENTED`（单测会盯）。

---

### 5 小结

- R12 没有改任何运行期语义，只增加了一层**观测精度**（服务 → code → 频次）；
- 这一层是语义化的必要条件：没有它，改写就是盲改；
- 177 个单测全绿，构建通过。

---


# 第三十九部分 结构对齐状态盘点（R13）

> 时间：2026-12-04
> R13 是一次**收敛盘点**：把"结构对齐到什么程度""还差什么"用可核对的数据写死，
> 避免后续轮次凭印象推进。数据来自本次构建与源码统计（非叙述）。

---

### 1 已对齐（可核对）

| 维度 | 数据 | 证据 |
|---|---|---|
| GBox 分层包 | **20 个包 → 我们 17 个 engine 子包**（`ad`/`openid` 明确不做；`p000` 由 `systemservice` 承接） | `engine/{proxy,reflect,systemservice,servicehook,client,application,server,context,jni,gms,extension,utils,model,trace,logger,event,annotation}` |
| 组件桩 | **代码 1200 个**（12 族 × 100） + **manifest 1200 条声明** | `ComponentProxyStubs.kt` 1200 个 `class`；manifest 1200 处 `ComponentProxyStubs$` |
| 桩命名/编码 | `<Family><两位十六进制槽号>`；`stubId = userId*100000 + family*100 + slot-1` | `StubRegistry` + 单测（可逆性/族序锁定） |
| 槽位进程 | **64 个** `:g1..:g64`（对应 GBox `:vlapp01..64`），槽位上限 100 | `SlotProcesses.COUNT=64`、`AppRegistry.MAX_SLOTS=100` |
| 宿主业务包 | 5 个留在顶层（installer/storage/preset/store/account），对应 GBox 宿主 `com.gbox.android.*` | docs/32 §2 |
| 引擎源码规模 | **71 个文件**（不含生成的 1200 桩类与 128 个槽位组件） | 本次统计 |
| 单测 | **177 个全绿** | 本次构建 |
| 提交 | 90 | `git rev-list --count` |

---

### 2 部分对齐（结构在、覆盖不全）

| 项 | 现状 | 差距 |
|---|---|---|
| 系统服务 Hook | `p000` 名单 6 个服务，**语义 2**（`activity`/`notification`）+ **观察 4**（`package`/`user`/`location`/`telephony`） | 语义化覆盖 2/6 |
| 观察精度 | 已有"服务→code→频次"直方图（R12） | 尚未用真实数据挑出第一个语义 handler |
| ActivityThread 托管 | `InstrumentationProxy` + `ActivityThreadHook` + `LaunchClassResolver` 就位 | **开关未打开**，需真机 |
| 组件接管语义 | 桩已存在、`StubDispatch` 已接事件总线 | "桩→guest"后 `onActivityResult`/`launchMode`/状态恢复仍待真机验证 |
| `server` 层 | `GuestActivityHost`/`GuestServiceHost`/`GuestProviderHost` 三个 | GBox 该层 169 个类；我们只覆盖 Activity/Service/Provider 三条主链 |

---

### 3 未对齐（明确不做或有硬约束）

| 项 | 原因 |
|---|---|
| `ad`（广告）、`openid`（OPPO HeyTap 账号桥） | 商业/设备特化，本项目不做 |
| 类数量级（GBox ~1000 手写类） | 结构对齐 ≠ 实现等量；我们的实现按需推进 |
| `p000` 的 97 个 Hook | 逐条补齐是长期工作（R13 后仍为 2 语义 + 4 观察） |
| 真机验证 | 当前无设备；托管开关、观察层、无障碍代跑都需上机 |

---

### 4 结论：结构已"对齐"，未"一模一样"

- **结构层面**：GBox 的包分层、组件桩数量与命名、槽位进程数、`stubId` 编码、
  manifest 声明方式——六条硬指标全部对齐，且是**可核对的数据**（见 §1）；
- **实现层面**：语义化覆盖、Hook 数量、`server` 层类数仍差一个量级；
- **验证层面**：ActivityThread 托管开关与多处运行时行为仍待真机。

因此目标**不能标记为完成**：结构骨架已同构，但"一模一样"还差实现体量与真机验证。

---

### 5 R14 起的优先级（按可验证性排序）

1. **真机一轮**（最高优先）：跑 docs/17、18、19、21、25 的验收清单，把"代码完成"变成"实测通过"；
2. 打开 ActivityThread 托管开关并验证 5 项 Activity 语义（`onActivityResult`/`launchMode`/状态恢复/转场/多窗口）；
3. 用 R12 的直方图挑第一个语义 handler（`location`），把语义覆盖推到 3/6；
4. `server` 层按 GBox 的 `virtualservice` 细化（Activity 生命周期分流、Relaunch、Result 回传）。

---

### 6 小结

R13 不新增代码，只把"做到什么程度"变成一张可核对表。
**结论：结构已对齐，实现与验证仍有明确缺口，目标保持 active。**

---


# 附录 A 组件与关键类清单

> 完整清单见同目录 **`A-组件清单.csv`**（1378 条：activity 909 / service 325 / provider 125 / receiver 19，字段：type,name,process,exported,authorities,permission）。本文件只列“需要理解的角色”。

---

### A.1 规模统计

| 类型 | 总数 | 其中容器 Stub | 其中业务/第三方 | 导出 |
|---|---|---|---|---|
| activity | 909 | 800 | 109 | 17 |
| service | 325 | 500（Service/Foreground/Telecom 各 100 + 200 业务/第三方） | 25 | 12 |
| provider | 125 | 100 | 25 | 4 |
| receiver | 19 | 0 | 19 | 8 |

> 注：service 的 325 = 100(Service) + 100(ForegroundService) + 100(TelecomService) + 25(业务)。导出组件共 **41** 个，是攻击面审计的重点（见 A.5）。

---

### A.2 容器（vlite）关键组件

| 组件 | 类型 | 作用 |
|---|---|---|
| `com.vlite.sdk.server.ServerProvider` | provider | 容器**服务端入口**（authority `com.gbox.android.vlite.provider`），客户端通过它拿 Server 的 Binder |
| `com.vlite.sdk.server.proxy.ContentProviderProxy` | provider | 虚拟 App 的 ContentProvider 统一代理（`com.gbox.android.cp_proxy`） |
| `com.vlite.sdk.server.proxy.ContentProviderResourceProxy` | provider | 资源型 Provider 代理（`com.gbox.android.cp_resource`），给虚拟 App 提供资源访问 |
| `ComponentProxyStubs$Activity01..64` × 8 形态 | activity | 虚拟 Activity 的宿主壳（普通/竖屏/横屏/PIP/PIP竖/PIP横/对话框/对话框横） |
| `ComponentProxyStubs$Service01..64` / `ForegroundService..` / `TelecomService..` | service | 虚拟 Service / 前台 Service / 电信服务 |
| `ComponentProxyStubs$ContentProvider01..64` | provider | 虚拟 Provider 的占位 |
| `com.vlite.sdk.proxy.StubService` | service(基类) | 虚拟 Service 的宿主壳基类，内部维护 `Map<String, Binder>` 与虚拟服务注册表 |
| `PendingActivityProxyStub` / `PendingServiceProxyStub` / `PendingReceiverProxyStub` | activity/service/receiver | PendingIntent 虚拟化（把虚拟 App 的 PendingIntent 换成宿主的） |
| `com.vlite.sdk.proxy.NotificationServiceStub` | service | 通知监听（`BIND_NOTIFICATION_LISTENER_SERVICE`），用于容器内通知管理 |
| `com.vlite.sdk.proxy.IntentChooserActivity` | activity | 容器内“选择器”（分享/打开方式） |
| `com.vlite.sdk.proxy.RequestPermissionsActivity` | activity | 容器内权限申请代跑 |
| `com.vlite.sdk.proxy.ShortcutForwardActivity` | activity | 快捷方式跳转中转（桌面快捷方式 → 虚拟 App） |
| `com.vlite.sdk.proxy.ChooseTypeAndAccountActivity` / `ChooseAccountTypeActivity` / `GPAddAccountActivity` | activity | **账号选择/添加账户 UI**（容器自己实现，替代系统/GMS 的账户界面） |
| `com.vlite.sdk.server.virtualservice.job.ProxyJobService` / `JobServiceProxyStub` | service | JobScheduler 虚拟化 |
| `com.vlite.sdk.extension.vpn.ProxyVpnService` | service | **声明但空实现**（150 字节），预留的按应用 VPN 能力，本版本未启用 |
| `com.vlite.sdk.proxy.ResolverActivity` | activity | 解析器（隐式 Intent 选择） |

---

### A.3 宿主（GBox）关键组件

| 组件 | 类型 | 作用 |
|---|---|---|
| `SplashActivity` | activity | 启动页；初始化容器、检查预置包 |
| `MainActivity` | activity | 主界面（应用列表） |
| `LaunchAppActivity` | activity(导出) | 启动容器内应用（供外部/快捷方式调用） |
| `ShortcutLaunchAppActivity` | activity(导出) | 桌面快捷方式入口 |
| `CloneActivity` | activity | 克隆/多开 |
| `AppInstallerActivity` / `InstallAppDialogActivity` | activity | APK 安装（容器内） |
| `MicroGForceInstallActivity` | activity | 强制安装/修复 microG |
| `GpErrorDialogActivity` / `UnableStartGmsGooglePlayDetailsActivity` | activity | Play/GMS 异常兜底提示 |
| `RegionActivity` / `DeviceBrandChooseActivity` | activity | 地区、机型选择（影响容器内 Build/CountryIso） |
| `SettingsActivity` / `AdvancedSettingActivity` / `AppSettingsActivity` / `PermissionSettingsActivity` | activity | 设置体系 |
| `GoogleAccountManagerActivity` | activity | Google 账号管理入口 |
| `WebActivity` / `Enterprise*WebActivity` / `XWebActivity` | activity | 内置浏览器壳（拦截 `accounts.google.com`、`auth_token=` 等） |
| `DeeplinkActivity` / `GoogleMapDynamicLinkActivity` | activity(导出) | 深链 |
| `PendingIntentProxyActivity` | activity(导出) | PendingIntent 代理 |
| `com.gbox.android.components.CustomAuthenticationService` | service(导出) | **自建 AccountManager 服务**（`AbstractAccountAuthenticator` 实现） |
| `com.gbox.android.components.WhatsAppAuthenticationService` | service(导出) | WhatsApp 专用账号认证适配 |
| `WhatsAppContactsSyncAdapterService` | service(导出) | WhatsApp 通讯录同步适配 |
| `CustomAccountReceiver` | receiver(导出) | 账号变更广播 |
| `BootCompletedReceiver` | receiver(导出) | 开机自启 |
| `com.gbox.android.provider.CheckEnvProvider` | provider | 供 microG 检查“是否运行在 GBox 内”（权限 `com.gbox.android.mg.checkenv`） |
| `com.gbox.android.provider.HostApiServiceProvider` | provider | 宿主 API 通道（`com.gbox.android.host_api`） |
| `com.gbox.android.provider.UpdateInfoContentProvider` | provider(导出) | 更新信息（authority 含 `updateinfo`/`updateappinfo`） |
| `com.gbox.android.listeners.GPContentProvider` | provider | Play 相关数据通道 |
| `ShortcutService` | service | 快捷方式管理 |
| `DownloadContentProvider` | provider | 下载中心数据（`com.gbox.android.download.api`） |
| `CustomEventProvider` / `CustomEventMainProcessProvider` | provider | 跨进程事件总线 |

---

### A.4 第三方 SDK 带入的组件（可裁剪）

| 来源 | 组件 |
|---|---|
| 华为 HMS Push / AGC | `HmsMsgService`、`PushMsgReceiver`、`PushReceiver`、`PushProvider` |
| 华为广告（PPS） | `PPSLauncherActivity`、`PPSECProvider` |
| 华为 DTM（动态标签） | `PreviewActivity`、`VisualActivity` |
| AndroidX WorkManager | `SystemJobService`、`DiagnosticsReceiver` |
| AndroidX ProfileInstaller | `ProfileInstallReceiver` |
| 小图/图库（PictureSelector） | `PictureSelectorSupporterActivity` 等 |
| Bugly / xCrash | 无组件（仅 so） |

复刻时这些**全部不要**，体积可从 118 MB 降到 10 MB 级。

---

### A.5 导出组件（攻击面）清单

41 个导出组件里，需要重点审计的：

| 组件 | 风险 |
|---|---|
| `LaunchAppActivity`、`ShortcutLaunchAppActivity` | 任意应用可拉起容器内应用（越权启动） |
| `UpdateInfoContentProvider` | 导出 Provider，需校验调用方 |
| `CustomAuthenticationService`、`WhatsAppAuthenticationService` | 导出账号服务，可能被第三方伪造请求 |
| `PendingActivityProxyStub`、`PendingServiceProxyStub`、`PendingReceiverProxyStub` | PendingIntent 代理，需防伪造 |
| `ServerProvider`、`ContentProviderProxy`、`ContentProviderResourceProxy` | 容器核心通道，必须做权限校验 |
| `ProxyVpnService` | `BIND_VPN_SERVICE`，虽空实现也应移除或加权限 |
| 华为推送/广告组件 | 第三方 SDK，建议整体移除 |

---

### A.6 关键类角色速查（容器）

| 类 | 角色 |
|---|---|
| `com.vlite.sdk.a` | 对外门面实现（532 行），几乎所有 API 转发到 `p000.*` / `server.*` / `client.*` |
| `com.vlite.sdk.i` | SDK 初始化与配置入口（`context.i.m()` 用来判断“当前是否在容器子进程”） |
| `com.vlite.sdk.c` / `g` | 门面接口与其抽象实现 |
| `com.vlite.sdk.application.InstrumentationProxy` | `Instrumentation` 全量委托包装（生命周期总闸） |
| `com.vlite.sdk.servicehook.a` | 动态代理 Hook 基类（`d()` 前置、`g()` 后置、`h` 结果容器） |
| `com.vlite.sdk.context.i` | 容器 Context（主线程 Handler、当前进程判断、全局 Context） |
| `com.vlite.sdk.jni.Native` | native 方法声明（IO/属性/地址拦截） |
| `com.vlite.sdk.gms.a` | GMS 白名单/常量（字符串加密） |
| `com.vlite.sdk.gms.proxy.a` | Binder 代理基类（`getBase()`、`isCallerScoped()`） |
| `com.vlite.sdk.gms.proxy.b` | 身份改写代理（`Binder.clearCallingIdentity/restoreCallingIdentity`） |
| `com.vlite.sdk.proxy.i` | 所有 Activity Stub 的基类（`onCreate` → compat 检查 → 可能 `finishAndRemoveTask`） |
| `com.vlite.sdk.proxy.StubService` | 虚拟 Service 基类，内部 `Map<String,b>` 与 `b.a(Binder,String)` 注册表 |
| `com.vlite.sdk.compat.LiteCompatibility` | ROM/版本兼容开关（行为降级） |

---


# 附录 B 配置与数据格式

> 目的：给出“可实现的契约”。GBox 原有的文件名/字段仅作参照，我们用自己的 schema，但保持**向后兼容的读取能力**。

---

### B.1 预置应用清单（沿用 GBox 的格式，已验证可用）

`assets/preset_app_versions.json`（真实样本，节选）：

```json
{
  "com.android.vending.mgc": {
    "version_name": "40.2.48-gbox-0708",
    "size": 3468804,
    "sha256": "0914021aaeb27ca254fe8dff7bae791568f82009ebd5ffce286b3e4abd19e111",
    "version_code": 84024869,
    "asset_path": "preset_apps/MGC.apk"
  },
  "com.gbox.android.helper": {
    "version_name": "1.0.23",
    "size": 7012673,
    "sha256": "8dc144008507189ff36b88a25fc9b067f5c832edba3e9e50c8e663e4ec9323d4",
    "version_code": 123,
    "asset_path": "preset_apps/gbox-helper.apk"
  },
  "com.android.vending": {
    "version_name": "40.0.13-23 [0] [PR] 612537281",
    "size": 61718181,
    "sha256": "c56dedb39391b25ab35b25d8045300f0147582026a74d2d8f1e581b2cebcb88a",
    "version_code": 84001300,
    "asset_path": "preset_apps/gpstore400013.apk"
  },
  "com.google.android.gms": {
    "version_name": "25.09.52 (092007-789889203)-gbox-0920",
    "size": 39732061,
    "sha256": "ff7bffc4af468cd0e706f72da632be2bff4dab9689b08f8ef53b0e302e0c721a",
    "version_code": 250952077,
    "asset_path": "preset_apps/MG-250952077.apk"
  }
}
```

**OpenGBox 版本**（新增字段用 `+` 标注）：

```json
{
  "schema": 2,
  "packages": {
    "com.google.android.gms": {
      "kind": "gms",
      "source": { "type": "url", "url": "https://github.com/microg/GmsCore/releases/download/vX.Y.Z/…apk" },
      "version_name": "…",
      "version_code": 0.0,
      "size": 0,
      "sha256": "…",
      "signer_sha256": "…",
      "required": true,
      "auto_install": true
    }
  }
}
```

校验顺序：`size → sha256 → APK 签名指纹（signer_sha256） → minSdk ≤ 设备`。任一失败即中止并要求用户手动安装。

---

### B.2 容器安装登记（`users/<id>/apps.json`）

```json
{
  "schema": 1,
  "userId": 0,
  "apps": {
    "com.example.app": {
      "packageName": "com.example.app",
      "versionName": "1.2.3",
      "versionCode": 123,
      "virtualUid": 10023,
      "slot": 3,
      "abi": "arm64-v8a",
      "targetSdk": 34,
      "minSdk": 26,
      "label": "Example",
      "icon": "icons/com.example.app.png",
      "installedAt": 1764300000000,
      "updatedAt": 1764300000000,
      "source": "store|local|preset",
      "splits": ["base.apk", "split_config.arm64_v8a.apk"],
      "signatures": ["AB:CD:…"],
      "flags": { "debuggable": false, "system": false, "cloned": false },
      "permissions": { "granted": ["android.permission.CAMERA"], "denied": [] },
      "launchComponent": "com.example.app/.MainActivity",
      "disabled": false
    }
  }
}
```

写入策略：先写 `apps.json.tmp` → `fsync` → `rename`（防截断损坏；GBox 商业版更新日志里 744/749 条正是这类问题）。

---

### B.3 设备信息模板（`users/<id>/profile.json`）

```json
{
  "schema": 1,
  "id": "pixel8",
  "label": "Pixel 8 (Android 14)",
  "build": {
    "BRAND": "google", "MANUFACTURER": "Google", "MODEL": "Pixel 8",
    "DEVICE": "shiba", "PRODUCT": "shiba", "BOARD": "shiba",
    "HARDWARE": "shiba", "FINGERPRINT": "google/shiba/shiba:14/UQ1A.240205.004/11269751:user/release-keys",
    "ID": "UQ1A.240205.004", "TAGS": "release-keys", "TYPE": "user",
    "DISPLAY": "UQ1A.240205.004", "BOOTLOADER": "ripcurrent-14.1-11269751",
    "SOC_MANUFACTURER": "Google", "SOC_MODEL": "Tensor G3"
  },
  "properties": {
    "ro.product.model": "Pixel 8",
    "ro.product.brand": "google",
    "ro.build.version.sdk": "34",
    "ro.build.version.release": "14",
    "ro.build.version.security_patch": "2024-02-05",
    "ro.opengles.version": "196610",
    "ro.sf.lcd_density": "420",
    "ro.product.cpu.abilist": "arm64-v8a,armeabi-v7a,armeabi"
  },
  "display": { "widthPx": 1080, "heightPx": 2400, "densityDpi": 420 },
  "locale": { "language": "en", "country": "US", "timezone": "America/Los_Angeles" },
  "network": { "operatorAlpha": "T-Mobile", "mcc": "310", "mnc": "260", "countryIso": "US" }
}
```

一致性要求（否则会引发检测）：`Build.MODEL` 必须与 `ro.product.model` 一致；`SDK/RELEASE` 与容器实际运行版本不能矛盾；`abilist` 必须包含设备真实 ABI。

---

### B.4 GMS 兼容策略（`gms-profile.json`，可热更新但只从本地读取）

```json
{
  "schema": 1,
  "gms": {
    "package": "com.google.android.gms",
    "reportedVersionCode": 250952077,
    "reportedVersionName": "25.09.52 (092007-789889203)",
    "signatureDerBase64": "MIIEQzCCAqugAwIBAgIJA…",
    "signatureSha256": "…",
    "modules": ["auth", "games", "location", "gcm", "maps", "cast", "wallet", "nearby", "phenotype", "droidguard"],
    "serviceActions": [
      "com.google.android.gms.common.service.START",
      "com.google.android.gms.auth.api.signin.service.START",
      "com.google.android.gms.games.service.START",
      "com.google.android.gms.location.internal.LocationService",
      "com.google.android.c2dm.intent.REGISTER"
    ]
  },
  "vending": {
    "package": "com.android.vending",
    "reportedVersionCode": 84001300,
    "signatureSha256": "…"
  },
  "playStoreChecks": {
    "fakeSignatureForGms": true,
    "fakeSignatureForVending": true,
    "relaxVersionCheck": true
  }
}
```

约束：

- `signatureDerBase64` 只用于**返回证书字节**给调用方比对，不涉及私钥，不用于签名任何东西。
- `relaxVersionCheck` 仅影响“我们自己的应答表”，不修改任何第三方 APK。
- 该文件不得从网络下发（防止被投毒），只随版本发布。

---

### B.5 槽位与进程映射（`users/<id>/slots.json`）

```json
{
  "schema": 1,
  "slots": {
    "1": { "userId": 0, "pkg": "com.google.android.gms", "pid": 12345, "startedAt": 1764300000000 },
    "3": { "userId": 0, "pkg": "com.example.app", "pid": 12350, "startedAt": 1764300005000 }
  },
  "capacity": 64
}
```

规则：

- 槽位号 = 进程名后缀（十六进制，`01`..`40`），一个槽位同一时刻只服务一个 `(userId, pkg)`。
- 进程退出 → 槽位置空，但 `app.slot` 保留作为“偏好槽位”（下次启动复用，减少冷启动开销）。
- 槽位耗尽 → 按 LRU 杀进程回收；连续失败 3 次 → 上报本地事件。

---

### B.6 权限策略（`users/<id>/permissions.json`）

```json
{
  "schema": 1,
  "policy": {
    "com.example.app": {
      "default": "ask",
      "granted": ["android.permission.CAMERA"],
      "denied": ["android.permission.READ_CONTACTS"],
      "autoGrant": ["android.permission.INTERNET", "android.permission.VIBRATE"]
    }
  },
  "sensitive": [
    "android.permission.READ_SMS", "android.permission.READ_CALL_LOG",
    "android.permission.ACCESS_FINE_LOCATION", "android.permission.READ_CONTACTS"
  ]
}
```

约定：`sensitive` 列表中的权限**永不自动授予**，必须在容器 UI 里由用户显式确认（这也是与“恶意软件载体”划清界限的设计）。

---

### B.7 日志与诊断包（`files/logs/`）

```
logs/
├── container-2026-11-29.log      # 容器内核日志（滚动，7 天）
├── crash/<pkg>-<ts>.txt          # 崩溃栈（xCrash 产出）
└── diag-<ts>.zip                 # 用户手动导出的诊断包
```

诊断包内容：设备信息（脱敏 IMEI/序列号）、容器配置、应用清单（仅包名/版本）、最近 200 行日志、崩溃栈。**不含**：账号、token、聊天内容、文件内容、剪贴板。

---

