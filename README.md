# OpenGBox

在**没有 Google 服务（GMS）的 Android 设备**上，以容器方式运行依赖 GMS 的应用，并在容器内提供一套 GMS 兼容环境。

不需要 root，不改系统，不在设备上安装任何额外的 Google 组件——所有东西都跑在 OpenGBox 自己的进程空间里，卸载 OpenGBox 即完全清除。

- 语言 / UI：Kotlin + Jetpack Compose + Material Design 3
- 许可证：Apache-2.0
- 目标平台：Android 8.0+（minSdk 26），arm64-v8a / armeabi-v7a

---

## 它能做什么

**把应用装进容器**

- 从系统文件选择器添加 APK，或在文件管理器里「用 OpenGBox 打开」
- 「从本机添加」：把设备上已安装的应用复制进容器库
- 容器库独立于系统安装状态：装进容器不等于装进系统，反之亦然
- 同包名多开（每个实例独立的 APK 副本、数据目录、进程与伪 uid）

**把应用跑起来**

- 容器内启动，宿主进程里承载 guest 的 Activity / Service / ContentProvider
- 完整生命周期：`onCreate → onStart → onResume → onPause → onStop → onDestroy`，多页面跳转与返回栈
- 触摸、键盘、输入法三条输入通路都已接到 guest 视图树
- guest 的界面由宿主驱动绘制，滚动、动画、Fragment 切换、列表更新都能正常刷新
- 每个应用落在独立的 `:gN` 进程（共 64 个槽位），崩溃互不影响

**GMS 兼容**

- 可选地把 microG 内置进 APK：首次启动自动装进容器，之后打开即用，不需要在设备上安装任何外部 APK
- 容器内 GMS 环境可识别、可自检、可注册设备
- Google 账号：登录页、WebView 输入、账号与 token 落库全部在容器内完成
- 应用读到的 `ApplicationInfo.uid` 是容器分配的伪 uid，不是宿主 uid

**数据隔离**

- 私有目录：`/data/data/<pkg>`、`/data/user/N/<pkg>`、`/data/user_de/N/<pkg>`
- 外部存储：`Android/data`、`Android/obb`、`Android/media`，以及 `/sdcard`、`/storage/self/primary` 别名
- 每个应用 32 条路径前缀映射到容器私有目录，读写都走重定向

**其它**

- 商店管线：目录 JSON → 下载校验 → split APK / OBB 安装 → 运行期合并
- 更新检查、桌面快捷方式、通知角标、悬浮球、无障碍代理
- 完整性校验兼容策略：直通 / 远程真机代签 / 空快照（verdict 由 Google 服务器签发，客户端无法凭空生成）

---

## 快速开始

```powershell
# 1. 准备 JDK 17 与 Android SDK（compileSdk 37）
# 2. （可选，推荐）把 microG 内置进 APK —— 之后无需在设备上安装任何外部 APK
powershell -NoProfile -ExecutionPolicy Bypass -File tools\fetch_bundled_presets.ps1
# 3. 构建
cd OpenGBox-app
./gradlew :app:assembleDebug
```

产物：`OpenGBox-app/app/build/outputs/apk/debug/app-debug.apk`

| 构建方式 | 体积 | 说明 |
|---|---|---|
| 不抓内置包 | ~25 MB | 仅容器本体，microG 在应用内在线下载 |
| 抓内置包后 | ~120 MB（debug）/ ~97 MB（release） | 自带 microG，首启自动装进容器 |

> 内置包属于「容器内的 microG」：卸载 OpenGBox 会一并清除，也不需要打开「允许安装未知来源」。

---

## 工作原理（简要）

```
┌─────────────────────────── OpenGBox 宿主进程 ───────────────────────────┐
│  Compose UI（首页 / 设置 / 商店）                                        │
│                                                                          │
│  ProxyActivity ── 一个真实 Activity 承载一个 guest 页面                   │
│    ├─ DexClassLoader（多 APK dexPath，父加载器 = boot）                   │
│    ├─ 独立 Resources（AssetManager 挂 base + split）                      │
│    ├─ GuestContext（包名/资源/私有目录/服务绑定全部指向 guest）            │
│    └─ 绘制桥 + 触摸桥 + 键盘桥（guest 视图树 ↔ 宿主窗口）                  │
│                                                                          │
│  框架 Hook 层（hidden API）                                              │
│    ├─ IActivityTaskManager ← startActivity 改写成容器页跳转               │
│    ├─ IActivityManager     ← getContentProvider 回答容器内 provider       │
│    ├─ IAccountManager      ← 账号查询/写入/token 由容器存储应答            │
│    └─ ServiceManager.sCache ← 通知等服务的转发与观察                      │
│                                                                          │
│  libopengbox-io.so（arm64/armv7）                                        │
│    ├─ 路径重定向：open/stat/access/readlink + mkdir/rename/unlink/…        │
│    ├─ 属性伪装与 /proc/self 过滤                                         │
│    └─ uid 伪造：getuid/geteuid 返回容器分配的伪值                          │
└──────────────────────────────────────────────────────────────────────────┘
        │ 每个应用/实例落到独立子进程
        ├── :g1  guest A
        ├── :g2  guest B
        └── …   共 64 个槽位
```

1200 个组件桩（12 族 × 100）在 manifest 里预声明，guest 的 Activity / Service / Provider 通过这些桩实例化，从而绕过「guest 组件不在宿主 manifest 里」这一根本限制。

---

## 已验证 / 待验证

在 Android 15（API 35）模拟器上逐项验证过：

| 能力 | 状态 |
|---|---|
| 容器安装 / 启动 / 卸载 / 多开 | ✅ |
| guest 界面渲染（含 Fragment 切换、列表刷新） | ✅ |
| 触摸点击、键盘输入、WebView 输入框 + IME 连接 | ✅ |
| 多页面跳转、返回栈、路由页正确退出 | ✅ |
| microG 设置页 / 自检 / 设备注册页 | ✅ |
| Google 账号登录页 → WebView 加载真实登录表单 → 表单提交 | ✅ |
| 内容提供者：`ContentResolver` 命中容器内 provider（不再返回 null cursor） | ✅ |
| 账号数据面：写入 → `getAccountsByType` / `peekAuthToken` 读回 | ✅ |
| uid 伪造（数据面）：`ApplicationInfo.uid` 返回伪值，与进程真实 uid 不同 | ✅ |
| 路径重定向规则下发（32 条/应用）+ JNI 绑定 | ✅ |

需要 **arm64 真机** 才能验证的部分（模拟器上 inline hook 后端不可用，运行时会明确报「降级模式」而非静默失败）：

| 能力 | 状态 |
|---|---|
| libc inline hook（读/写路径实际拦截） | 代码完成，待真机 |
| `getuid`/`geteuid` 伪造的 native 半边 | 代码完成，待真机 |
| 属性伪装与 `/proc/self` 过滤的实际效果 | 代码完成，待真机 |

---

## 工程结构

```
OpenGBox-app/
├── app/                      宿主 UI（Compose + MD3）
├── core/                     容器引擎（与 UI 解耦）
│   ├── engine/
│   │   ├── proxy/            容器页、槽位进程、组件桩、StubRegistry
│   │   ├── client/           APK 加载、GuestAppInstance、GuestContext 装配
│   │   ├── server/           guest Activity / Service / Provider 宿主
│   │   ├── context/          GuestContext、系统服务的容器侧应答
│   │   ├── systemservice/    AM/ATMS 代理、通知桥、服务观察层
│   │   ├── servicehook/      Binder 转发代理、跨进程通信
│   │   ├── gms/              GMS/microG 兼容层、PackageManager 应答
│   │   ├── application/      ActivityThread 托管入口
│   │   ├── reflect/          hidden API 访问（Unsafe + 反射回退）
│   │   ├── jni/              native 门面、路径规则、伪 uid 推导
│   │   └── extension/        悬浮球、无障碍代理
│   ├── account/              容器账号存储与服务注入
│   ├── installer/            APK 解析、安装、manifest 解析
│   ├── storage/              注册表、私有目录布局、设置
│   └── src/main/cpp/         libopengbox-io.so（ShadowHook 基座）
├── probe-guest/              最小 GMS 探针（协议抓取用）
└── docs/                     设计与实现文档
```

---

## 调试入口

`ProbeActivity` 提供几个 adb 直达入口，绕开 UI 做验证：

```bash
# 导入一个 APK 到容器
adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.import /data/local/tmp/app.apk

# 按包名启动容器内的应用
adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.launch com.android.vending

# 直接启动某个具体组件
adb shell am start -n com.tony.opengbox/.ProbeActivity \
  --es probe.launch com.google.android.gms \
  --es probe.component org.microg.gms.ui.MainSettingsActivity

# 验证账号写/读闭环
adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.listAccounts 1
```

容器运行日志：`adb shell run-as com.tony.opengbox cat files/diag/engine.log`

---

## 已知限制

- **native hook 依赖 ABI**：inline hook 后端目前只覆盖 arm64-v8a / armeabi-v7a。x86_64 上库仍会加载并导出全部 JNI 方法，但只维护规则表、不接管 libc，日志里会明确标注「降级模式」。
- **签名伪装不可行**：自检里「包含正确签名」一项要求 APK 真实证书算出的摘要等于官方值，容器无法凭空构造；这不影响 GMS 功能本身。
- **完整性 verdict 不可伪造**：Play Integrity / SafetyNet 的判定由 Google 服务器签发，只能直通或远程真机代签。
- **microG 版 Play Store 没有商店界面**：它的入口页只做路由，真正的商店 UI 需要工作资料账号，容器目前不具备。
- **内置 microG 让安装包变大**：release 包约 97 MB，装进容器时磁盘峰值约 190 MB。
- **`getpid`/`getppid` 未伪造**：只做了 uid，避免破坏 binder 语义。

---

## 开发

```bash
cd OpenGBox-app
./gradlew :core:testDebugUnitTest   # 单元测试
./gradlew :app:assembleDebug        # 构建
```

提交规范：Conventional Commits（`feat` / `fix` / `refactor` / `docs` / `build` / `test` / `chore`）。

## 非目标

不分发 Google Play 商店本体、不做静默安装、不做账号池、不做任何形式的数据上报。

## 许可证

Apache License 2.0，见 [LICENSE](LICENSE)。
