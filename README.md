# OpenGBox

在缺少 Google 服务（GMS）的 Android 设备上，以**容器**方式运行依赖 GMS 的应用，并用 **microG** 提供 GMS 兼容能力。

本仓库包含两部分：

| 目录 | 内容 |
|---|---|
| `docs/` | 对商业产品 GBox 1.8.4.02 的逆向分析与开源仿制方案（架构、机制、路线图、风险、验收） |
| `OpenGBox-app/` | **仿制工程本体**（Android，Kotlin + Jetpack Compose + Material Design 3） |

---

## 快速开始

```powershell
# 1. 准备 JDK 17 与 Android SDK（compileSdk 37 / build-tools 36）
# 2. （可选但推荐）把 microG 内置进 APK —— 之后无需在设备上安装任何外部 APK
powershell -NoProfile -ExecutionPolicy Bypass -File tools\fetch_bundled_presets.ps1
# 3. 构建
cd OpenGBox-app
./gradlew :app:assembleDebug
```

产物：`OpenGBox-app/app/build/outputs/apk/debug/app-debug.apk`

| 构建 | 体积 | 说明 |
|---|---|---|
| 不抓取内置包 | ~25 MB | 只有容器本体，microG 需在应用内在线下载 |
| 抓取内置包后 | ~120 MB（debug）/ **97 MB**（release） | 自带 microG `-hw` 变体；**首次启动自动装进容器**，之后打开就能用 |

> 内置包是"容器内的 microG"，不是系统安装：卸载 OpenGBox 即一并消失，也不需要在设备上打开"允许安装未知来源"。

---

## 当前进度

| 里程碑 | 内容 | 状态 |
|---|---|---|
| M0 | 工程骨架（多模块、Compose、MD3、CI 可构建） | ✅ |
| M1 | **可用版**：容器库（APK 私有化安装/卸载/导入）、应用网格、详情、设置、GMS 环境识别 | ✅ |
| M2 | 容器运行时：单 Activity + 独立 Resources + `Activity.attach` 跑通 guest；Context 路径的 `startActivity` 转发、`bindService` 接管 | ✅ 真机跑通 |
| M2.6 | **多 Activity**：hidden API 层（Unsafe）、AM/ATMS 缓存实例替换、意图路由、容器页栈与返回键 | ✅ 代码完成，待真机验证 |
| M3.6 | **Service 容器化**：每包一份实例（与 Activity 共享 ClassLoader/Application）、`Service.attach` 生命周期、bind/start/stop | ✅ 代码完成，待真机验证 |
| M3.7 | **通知与推送**：`INotificationManager` 接管并重发到宿主通知栏、推送网关（华为通道判定 + 回环） | ✅ 代码完成，待真机验证 |
| M3.8 | **多进程**：8 个 guest 进程（`:g1..:g8`）、槽位路由、每个应用独立进程（崩溃/静态状态隔离） | ✅ 代码完成，待真机验证 |
| M3.9 | **跨进程 Service**：主进程中转 + 进程代理，`:g3` 可 bind `:g5` 里的服务并拿到真正的跨进程 Binder（含回调代理与死亡通知） | ✅ 代码完成，待真机验证 |
| M4.2 | **商店管线**：目录 JSON → 下载校验 → split/OBB 安装 → 运行期合并（多 dexPath/资源/native） | ✅ 代码完成，待真机验证 |
| M4.3 | **多开**：同应用多实例（`instanceId`，APK/数据/槽位/uid 隔离，上限 8 实例） | ✅ 代码完成，待真机验证 |
| M4.4 | **更新检查**：目录版本 vs 容器登记版本，商店页"可更新 / 更新到 x.y" | ✅ 代码完成，待真机验证 |
| M4.5 | **native 规则分组 + 实例号分进程**：同进程多应用互不覆盖，同包名多实例必不同进程 | ✅ 代码完成，待真机验证 |
| M4.6 | **角标与快捷方式**：通知 number 透传 + 厂商广播兜底；桌面快捷方式（钉桌面/长按菜单） | ✅ 代码完成，待真机验证 |
| M4.7 | **进程独占**：16 个 guest 进程 + 持久化分配表、native 进程归属声明 | ✅ 代码完成，待真机验证 |
| M4.8 | **悬浮窗/悬浮球 + 无障碍代理**：SYSTEM_ALERT_WINDOW 通路验证、无障碍能力转发 | ✅ 代码完成，待真机验证 |
| M4.9 | **guest 无障碍服务代跑**：宿主代跑 guest 的 AccessibilityService，事件按各自配置过滤 | ✅ 代码完成（监听类可用，操作类受系统架构限制） |
| M5.1 | **结构对齐 GBox R1**：1200 组件桩（12 族 × 100）、64 槽位进程、`stubId` 编码、manifest 声明对齐 | ✅ 构建 + 148 单测通过 |
| M5.2 | **结构对齐 GBox R2**：包分层归位（`engine/reflect`、`engine/systemservice`、`engine/servicehook`）+ 可重跑搬迁脚本 | ✅ 构建 + 148 单测通过 |
| M5.3 | **结构对齐 GBox R3**：`engine/client` 分层、`hook/` 清空、ActivityThread 托管入口（`InstrumentationProxy` + `LaunchClassResolver`） | ✅ 构建 + 151 单测通过 |
| M5.4 | **结构对齐 GBox R4**：`engine/server/virtualservice`、`engine/context`、`engine/servicehook` 三块归位 | ✅ 构建 + 151 单测通过 |
| M5.5 | **结构对齐 GBox R5**：`runtime/` 清零、`engine` 九层成型（含 `jni`）、槽位类与 manifest 类名同步 | ✅ 构建 + 151 单测通过 |
| M5.6 | **结构对齐 GBox R6**：顶层 9 包并入 `engine/*`（gms/proxy、gms/compat、extension、utils、model），引擎全部位于 `engine/`；产出 GBox↔我们的最终包对照表 | ✅ 构建 + 151 单测通过 |
| M5.7 | **结构对齐 GBox R7**：补齐 `engine/{logger,event,trace,annotation}`，GBox 的 20 个包全部有对应（`ad`/`openid` 明确不做）；桩层改为发事件 | ✅ 构建 + 158 单测通过 |
| M2.5 | 完整性校验兼容：扫描 + 策略 + `bindService` 拦截 + 回包形状注入 + 出站身份自洽化 + 远程代签 | ✅ 代码完成，待真机验证 |
| M3 | guest 私有存储隔离、Locale 注入、设备模板持久化；**native IO 重定向 / 属性伪装 / `/proc/self` 过滤已编译进 `libopengbox-io.so`（arm64 + armv7）** | ✅ 真机加载成功 |
| M3.5 | 反检测（照搬 GBox）：按包点名的开关、`/proc/self` 伪装、属性伪装的配置与下发链路 | ✅ 真机下发成功 |
| M4 | microG 组件：**内置 microG + 首装即就绪（装完打开就已经在容器里，删了自动补回）** + 官方 Release 打分选包 + 账号桥与 guest 可见的账号服务注入 | ✅ 代码完成，待真机验证 |
| M5 | GMS 应答：PackageManager 应答层 + **GMS broker 网关**（`IGmsServiceBroker.getService`） | ✅ 代码完成，待真机验证 |

产物与质量：`app-debug.apk` 24.8 MB（双 ABI、保留符号，供抓协议）/ `app-release-unsigned.apk` **2.16 MB**（R8 + 符号剥离）；**56 个单测**全绿。

**M1 已实现的功能**

- 添加 APK：右下角 FAB（系统文件选择器），或从文件管理器「用 OpenGBox 打开」
- 从本机添加：顶栏「手机」图标，把已安装应用复制进容器库（克隆）
- 应用网格 / 搜索 / 详情底部弹层（版本、大小、ABI、槽位、虚拟 UID、签名指纹）
- 移除应用：删除 APK、图标与登记记录
- 设置：主题（跟随系统 / 浅色 / 深色，Android 12+ 支持 Material You 动态取色）、GMS 环境状态、容器占用、关于
- 启动：优先走宿主已安装入口；仅容器内应用转 `ProxyActivity`，用 `PathClassLoader` 实际加载 guest Activity 类并如实显示结果

**已知限制**

- 包名改写受 parcel 布局限制（仅等长生效）；`startActivityForResult` 尚未打通
- Service / ContentProvider / 通知的容器化未做（完整性服务的 bindService 已接管）
- hidden API 依赖 `sun.misc.Unsafe`；若被收走，框架 Hook 会明确失败并退回单页模式
- 启动组件是启发式识别（优先 `MainActivity`），少数 APK 可能识别不准
- Play Integrity 的 verdict 由 Google 服务器签发：只能直通 / 远程真机代签 / 空快照，不能凭空生成
- 内置 microG 让 release 包变成 ~97 MB；安装到容器时磁盘峰值约 190 MB（详见 docs/18）
- 未做多用户/多开、快捷方式；release 包尚未真机验证（首次验证请用 debug）

**提交规范**：Conventional Commits（`feat` / `fix` / `refactor` / `docs` / `build` / `test` / `chore`），每个里程碑内按功能点拆分提交。

---

## 产品目标（当前里程碑：可用）

1. **应用库**：把任意 APK 装进 OpenGBox 的“容器库”，独立于系统安装状态；
2. **启动**：从库中启动应用，交给容器运行时（`ProxyActivity` + 独立类加载器）承载；
3. **GMS 兼容**：识别并引导安装 microG（不随包分发），提供 GMS 兼容配置（版本/签名/模块应答）；
4. **UI**：Material Design 3，布局与使用习惯对齐 GBox（首页应用网格 + 侧边/底部导航 + 设置 + 详情页）。

明确的**非目标**（见 `docs/10-风险许可证与合规.md`）：不分发 Google Play 商店、不做反检测/过风控、不做静默安装、不做账号池。

---

## 工程结构

```
OpenGBox-app/
├── app/                     宿主 UI（Compose + MD3）
├── core/                    容器核心（与 UI 解耦的纯 Kotlin/Android 库）
│   ├── model/               数据模型（InstalledApp / DeviceProfile / GmsProfile）
│   ├── storage/             注册表与文件布局（users/<id>/apps.json）
│   ├── installer/           APK 解析、安装/卸载、签名与体积校验
│   ├── runtime/             启动入口、ProxyActivity、类加载器、GuestContext
│   ├── hook/                hidden API 层、AM/ATMS 代理、意图路由
│   ├── integrity/           完整性策略、Binder 解析与身份改写、回包注入
│   ├── gms/                 GMS 兼容配置、broker 网关、microG 预置管理
│   └── cpp/                 native IO / 属性重定向（ShadowHook）
├── probe-guest/             最小 GMS guest 探针（真机协议抓取用）
└── docs/                    文档集（见仓库根 docs/）
```

---

## 与 GBox 的差异（摘要）

| 维度 | GBox | OpenGBox |
|---|---|---|
| 容器内核 | 闭源 vlite | 自研，Apache-2.0 |
| microG | fork 改版本号随包分发 | 官方 microG，容器层报数 |
| Play 商店 | 内置 58 MB | 不内置 |
| 商业化 | VIP/广告/埋点 | 无 |
| 隐私 | 多路上报 | 零上报 |

详细对比见 `docs/08-开源仿制总体设计.md`。

---

## 许可证

Apache License 2.0（见 `LICENSE`）。第三方组件许可见 `docs/10-风险许可证与合规.md`。
