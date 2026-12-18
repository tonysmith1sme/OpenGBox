# GBox 逆向分析与 OpenGBox 开源仿制计划

> **接续工作**请先看[反编译进度与待办](反编译进度与待办.md)和[容器实现与复测记录](gbox-audit/current-progress.md)。下文保留早期分析和设计预期，当前版本的验证范围以这两份记录为准。

本仓库是两件事的合集：

1. **逆向分析**：对 `GBox_1.8.4.02.apk`（包名 `com.gbox.android`）做静态分析，还原它“在容器里跑 GMS”的完整工作原理；
2. **仿制计划**：给出一个**开源、可复现、合规**的等价实现方案（代号 **OpenGBox**）的总体设计、路线图、风险与验收方案。

> 分析样本 SHA-256：`E19F71B249AE190067C52DE84C586696315B8E305192C56710961FA72334F5AD`
> 分析产物目录：`.analysis/`（反编译代码、提取的内置 APK、脚本、中间数据）

---

## 一分钟结论

| 问题 | 结论 |
|---|---|
| GBox 是什么？ | 一个“容器 + 假 GMS”的产品：自研容器内核 `com.vlite.sdk` + 内置 microG 改造版冒充 `com.google.android.gms` + 真 Play 商店 + 伴生 helper |
| 它怎么骗过系统？ | 组件代理（100 槽位 Stub）、7 组系统服务 Hook、native IO 重定向（ByteHook）、包/签名/版本伪造、Binder 调用身份改写、自建 AccountManager 服务 |
| 难在哪？ | 不在容器，在**让 Play 商店与第三方 SDK 相信 microG 就是官方 GMS**（版本号/签名/服务应答/账号链路） |
| 能复刻吗？ | 能。自研容器（Apache-2.0）+ 官方 microG（Apache-2.0）+ 开源商店客户端（GPL 隔离）即可覆盖 90% 场景 |
| 最大的坑？ | 借用 VirtualApp 系代码的许可问题、分发 Play 商店 APK、以及"服务端验签的完整性校验无法在客户端伪造"这一物理边界 |

---

## 文档导航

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

## 目录结构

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

## 复现分析

```powershell
# 1) 工具链（首次）
#    下载 Temurin JDK17 / apktool 3.0.3 / jadx 1.5.7 到 .tools/（步骤见 01）

# 2) 反编译
$env:JAVA_HOME='E:\OpenGBox\.tools\jdk-17.0.21.1+2'
java -Xmx4g -jar .tools\apktool.jar d -f -o .analysis\apktool GBox_1.8.4.02.apk
.tools\jadx\bin\jadx.bat -d .analysis\jadx --no-res --no-imports -j 8 GBox_1.8.4.02.apk

# 3) 统计数据
python .analysis\scripts\dex_stats.py GBox_1.8.4.02.apk
python .analysis\scripts\manifest_procs.py .analysis\raw\manifest_tree.txt
python .analysis\scripts\manifest_to_csv.py .analysis\raw\manifest_tree.txt docs\appendix\A-组件清单.csv
```

---

## 仿制工程的下一步

1. 读 [02](02-运行架构总览.md) → [08](08-开源仿制总体设计.md) → [09](09-实施路线图与里程碑.md)；
2. 按 08 §3 把 `OpenGBox-app/` 从“单模块脚手架”改成 `app / core-api / core-container / core-native / core-gmscompat / preset / helper` 多模块；
3. 从 09 的 **T0.2 Stub 生成器** 开始动手（这是所有后续工作的前置）；
4. 每完成一个里程碑，按 [11](11-测试与验证方案.md) 跑门禁。

---

## 使用边界（简述）

本项目面向“在缺少 Google 服务的设备上运行依赖 GMS 的普通应用”，在实现上**照搬 GBox 的容器与反检测手法**
（组件代理、系统服务 Hook、native IO/属性重定向、Binder 身份自洽、完整性请求接管，见 [14](14-反检测与Integrity照搬实现.md) 与 [17](17-离线实现补充（身份改写与多Activity）.md)）；
仍然**不提供**：静默安装分发、账号池/代登录、破解与去 DRM、分发 Google 专有二进制。
Play Integrity 这类由 Google 服务器签发 verdict 的校验，客户端只能"直通/远程代签/空快照"，无法凭空生成可通过验签的 token —— 这是协议边界，不是实现取舍。
