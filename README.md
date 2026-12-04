# OpenGBox

在没有 Google 服务（GMS）的 Android 设备上，以容器方式运行依赖 GMS 的应用。

不需要 root，不改系统，不往设备装任何额外组件 —— 全部跑在 OpenGBox 自己的进程空间里，卸载即清除。

Kotlin + Compose（Material 3） · Android 8.0+ · arm64-v8a / armeabi-v7a · Apache-2.0

## 能做什么

- **装应用**：文件选择器导入 APK，或「从本机添加」已安装的应用；支持 `.apks` / `.xapk` / `.apkm` / `.apkx`（含 xapk 的 OBB），同样支持同包名多开
- **跑应用**：宿主进程里承载 guest 的 Activity / Service / Provider，完整生命周期与返回栈，触摸、键盘、输入法三条通路都接到 guest 视图树
- **GMS 兼容**：内置 microG，首启自动装进容器；自检、设备注册、Google 账号登录（WebView 真实表单）全部在容器内完成
- **签名伪装**：容器内 GMS / Play Store 对外呈现 Google 官方证书，microG 自检的三项签名检查全绿
- **数据隔离**：`/data/data`、`/data/user/N`、`Android/{data,obb,media}`、`/sdcard` 等 32 条路径前缀映射到容器私有目录
- **商店**：Aurora Store 从 F-Droid 自动下载安装；Play Store 走 APKMirror（受 Cloudflare 限制，见「已知边界」）

## 快速开始

```powershell
# 1. 准备 JDK 17 与 Android SDK（compileSdk 37）
# 2. （可选）把 microG 内置进 APK，之后无需在设备上装任何外部 APK
powershell -NoProfile -ExecutionPolicy Bypass -File tools\fetch_bundled_presets.ps1
# 3. 构建
cd OpenGBox-app && ./gradlew :app:assembleDebug
```

产物：`OpenGBox-app/app/build/outputs/apk/debug/app-debug.apk`
体积：不内置约 25 MB；内置后 debug 约 120 MB / release 约 97 MB。

首次启动有三步引导：欢迎 → 选商店（Play Store / Aurora / 自行导入 / 跳过）→ 开始使用。

## 怎么实现的

一句话：**不在系统里改任何东西，只在边界上逐条应答。**

```
ProxyActivity（一个真实 Activity 承载一个 guest 页面）
  ├─ DexClassLoader（多 APK dexPath）+ 独立 Resources（base + split）
  ├─ GuestContext：包名 / 资源 / 私有目录 / 服务绑定全部指向 guest
  └─ 绘制桥 + 触摸桥 + 键盘桥

框架 Hook 层（hidden API）
  ├─ IActivityTaskManager ← startActivity 改写成容器页跳转
  ├─ IActivityManager     ← getContentProvider 回答容器内 provider
  ├─ IAccountManager      ← 账号查询/写入/token 由容器存储应答
  ├─ ServiceManager.sCache ← 通知等服务的转发与观察
  └─ PackageManager       ← uid 伪值 + 签名伪装

libopengbox-io.so（arm64/armv7）
  ├─ 路径重定向：open/stat/access/readlink + mkdir/rename/unlink/…
  ├─ 属性伪装与 /proc/self 过滤
  └─ getuid/geteuid 返回容器分配的伪值
```

1200 个组件桩（12 族 × 100）预声明在 manifest 里，guest 的组件通过这些桩实例化 —— 绕过「guest 组件不在宿主 manifest」这一根本限制。每个应用落在独立 `:gN` 进程（64 个槽位），崩溃互不影响。

## 状态

在 Android 15（API 35）模拟器上逐项验证过：

| 能力 | 状态 |
|---|---|
| 安装 / 启动 / 卸载 / 多开，四种容器格式 + OBB | ✅ |
| guest 界面渲染、Fragment 切换、多页面返回栈 | ✅ |
| 触摸、键盘、WebView 输入框 + IME | ✅ |
| microG 自检：服务、伴侣、**签名**三项全绿 | ✅ |
| Google 账号登录页 → WebView 真实表单 → token 落库 | ✅ |
| 内容提供者、uid 伪造（数据面）、路径规则下发 | ✅ |

**需要 arm64 真机**：libc inline hook、`getuid` 的 native 半边、属性伪装的实效。模拟器上库照常加载并导出全部 JNI，只是不接管 libc，日志会明确写「降级模式」。

## 已知边界

- **native hook 依赖 ABI**：只覆盖 arm64-v8a / armeabi-v7a
- **签名伪装在应答层**：改的是 `PackageManager` 的应答（`getPackageInfo` / `getPackageArchiveInfo` / `getInstalledPackages` / `checkSignatures` / `signingInfo`）。绕过 PM 直接读 APK 算签名的代码覆盖不到
- **`signingInfo` 依赖版本**：API 34+ 走新的四参构造，旧版本走反射 `SigningDetails`，后者未在旧系统实测
- **Integrity verdict 不可伪造**：判定由 Google 服务器签发，只能直通或远程真机代签
- **Play Store 下载受限**：APKMirror 有 Cloudflare，程序化请求一律 403，已降级为「用系统浏览器打开 + 自行导入」
- **microG 版 Play Store 没有商店界面**：入口页只做路由，真正的商店 UI 需要工作资料账号
- **`getpid`/`getppid` 未伪造**：只做 uid，避免破坏 binder 语义

## 调试

`ProbeActivity` 提供 adb 直达入口，绕开 UI 做验证：

```bash
adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.import /data/local/tmp/app.apk
adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.launch com.android.vending
adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.inspect /data/local/tmp/app.xapk
adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.listAccounts 1
```

容器日志：`adb shell run-as com.tony.opengbox cat files/diag/engine.log`

## 开发

```bash
cd OpenGBox-app
./gradlew :core:testDebugUnitTest   # 单元测试
./gradlew :app:assembleDebug        # 构建
```

提交规范：Conventional Commits（`feat` / `fix` / `refactor` / `docs` / `build` / `test` / `chore`）。

不分发 Google Play 商店本体，不做静默安装、账号池，不做任何形式的数据上报。

Apache License 2.0，见 [LICENSE](LICENSE)。
