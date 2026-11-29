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
# 2. 构建
cd OpenGBox-app
./gradlew :app:assembleDebug
```

产物：`OpenGBox-app/app/build/outputs/apk/debug/app-debug.apk`

---

## 当前进度

| 里程碑 | 内容 | 状态 |
|---|---|---|
| M0 | 工程骨架（多模块、Compose、MD3、CI 可构建） | ✅ |
| M1 | **可用版**：容器库（APK 私有化安装/卸载/导入）、应用网格、详情、设置、GMS 环境识别 | ✅ |
| M2 | 容器运行时：单 Activity + 独立 Resources + `Activity.attach` 跑通 guest；Context 路径的 `startActivity` 转发、`bindService` 接管 | ✅ 基础可用（Activity 内部跳转待框架 Hook） |
| M2.5 | 完整性校验兼容：扫描 + 策略 + `bindService` 拦截 + 本地桩 Binder + 远程代签客户端 | ✅ 框架可用，远程 token 回填待补 |
| M3 | guest 私有存储隔离、Locale 注入、设备模板持久化；**native IO 重定向 / 属性伪装 / `/proc/self` 过滤已编译进 `libopengbox-io.so`（arm64-v8a）** | ✅ 已构建，待真机验证 |
| M3.5 | 反检测（照搬 GBox）：按包点名的开关、`/proc/self` 伪装、属性伪装的配置与下发链路 | ✅ |
| M2.5+ | Play 商店 Integrity 空快照（GBox 式）、DroidGuard 绑定拦截 | ✅ |
| M4 | microG 组件：官方 Release 下载/校验/装进容器；账号桥（列表 + 取 token） | ✅ 代码完成，待真机验证 |
| M5 | GMS 应答：PackageManager 应答层（版本/FLAG_SYSTEM/gsf/可见性/服务查询） | ✅ 代码完成，待真机验证 |

**M1 已实现的功能**

- 添加 APK：右下角 FAB（系统文件选择器），或从文件管理器「用 OpenGBox 打开」
- 从本机添加：顶栏「手机」图标，把已安装应用复制进容器库（克隆）
- 应用网格 / 搜索 / 详情底部弹层（版本、大小、ABI、槽位、虚拟 UID、签名指纹）
- 移除应用：删除 APK、图标与登记记录
- 设置：主题（跟随系统 / 浅色 / 深色，Android 12+ 支持 Material You 动态取色）、GMS 环境状态、容器占用、关于
- 启动：优先走宿主已安装入口；仅容器内应用转 `ProxyActivity`，用 `PathClassLoader` 实际加载 guest Activity 类并如实显示结果

**已知限制**

- `ProxyActivity` 目前只做类加载验证，**还不能真正运行容器内的应用**（M2 目标：Instrumentation 注入 + Context/Resources 伪造 + 组件代理）
- 启动组件是启发式识别（优先 `MainActivity`），少数 APK 可能识别不准
- 未做多用户/多开、通知代理、快捷方式
- 未接入 microG 的容器内安装（当前只做环境识别与引导）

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
│   ├── runtime/             启动入口、ProxyActivity、类加载器
│   └── gms/                 GMS 兼容配置与 microG 预置管理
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
