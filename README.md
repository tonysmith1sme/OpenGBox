# OpenGBox

[容器工作进度与复测方法](docs/gbox-audit/current-progress.md)汇总了已验证的应用、最近的兼容性修改和仍待核对的范围。

在**没有 Google 服务的设备**上，用一个「容器」把依赖 GMS 的普通应用跑起来：不需要 root、不刷机、不改系统，卸载应用即完全清除。

> 例：华为 / 荣耀（HarmonyOS 兼容层）、刷了开源 ROM 的手机、厂商 ROM 里 GMS 被裁掉的机型 —— 这些设备上很多应用装不上、打开就闪退、或者卡在「需要 Google Play 服务」。

---

## 一、这个项目是做什么的

把 APK 装进 OpenGBox 的容器，容器替系统回答应用的那些问题：

| 应用会问 | 容器怎么答 |
|---|---|
| `com.google.android.gms` 装了吗？签名对不对？ | 内置 microG（或你自己导入的 GMS）以容器内组件的形式存在，包信息与签名由容器应答 |
| 帮我登录 Google 账号、拿 token | 容器内的 mock 账号，token 由容器存储管理，不接触真机账号数据 |
| 设备型号 / 运营商 / IMEI / 位置是什么？ | 按机型模板与伪造配置应答（可关） |
| 通知、剪贴板、网络状态、存储容量 | 容器自己的一套：通知转发到宿主通知栏（保留渠道/按钮，点按钮按组件类型**后台执行**），剪贴板容器内共享且不写宿主 |
| 设备的蓝牙/快捷方式 | 已配对设备与快捷方式列表对容器不可见；建快捷方式不再被系统拒绝 |
| 我能不能调这个权限 / 这个服务？ | 容器按「默认授予 + 可配置」应答，宿主权限面不变 |

几点边界（先看清再装）：

- **不做反检测的军备竞赛**：银行、支付、部分强风控应用在容器里就是不可用，这类应用请直接在真机用。
- **不内置 Play 商店**：商店需要你在引导页自己装（microG 伴侣 / Play Store / Aurora 二选一，或自行导入）。
- **一个应用一个容器进程**：容器内应用跑在独立进程里，崩溃不会带崩宿主。

支持 Android 8.0 及以上（`minSdk 26`），ABI：`arm64-v8a` / `armeabi-v7a` / `x86_64`。

---

## 二、怎么用

### 1. 安装

下载 APK 直接装。两种包：

- **debug 包**：保留完整符号，排查问题时用；
- **release 包**：体积小、已混淆。

> 若拿到的是 `-unsigned.apk`，需要自行签名后才能安装。

### 2. 首次引导（四步）

1. **欢迎**：一句话说明。
2. **权限**：读取账号 / 读取存储 / 悬浮窗 / 安装应用 / 无障碍，逐条说明「不给会怎样」，可一键授予，也可以直接「稍后再说」——任何一项都不影响打开应用。
3. **装商店**：microG 伴侣、Play Store（从 APKMirror 取）、自行导入，或跳过。
4. **开始使用**。

### 3. 添加应用

- 首页右下角按钮 → 选 APK（支持 APK / APKS / XAPK / APKM，带 OBB 也行）；
- 或者在文件管理器里「用 OpenGBox 打开」；
- 装好的应用出现在首页。

### 4. 日常使用

- 点应用图标进入**应用详情**，里面可以「启动」「多开」「卸载」；
- 容器内应用照常用：多页面返回栈、横竖屏、画中画、对话框、视频/相机画面、键盘输入法都跟随宿主；
- 通知会转发到宿主通知栏（保留标题、正文、进度、按钮，点按回到容器）；
- 「多开」是同一应用的多个实例，各自独立数据目录与进程，互不可见。

### 5. 设置里能调什么

| 分组 | 能做的事 |
|---|---|
| 外观 | 主题（跟随系统 / 浅色 / 深色） |
| 运行环境 | GMS 来源、microG 组件安装、Google 账号 |
| 容器与安全 | 容器引擎状态、完整性与反检测策略 |
| 扩展 | 悬浮球 / 悬浮窗权限、无障碍代理、安装未知应用 |
| 容器内伪造 | 位置、运营商、WiFi、网络状态、剪贴板、存储容量六个开关 + 假坐标；机型模板（10 个内置机型） |
| 设备信息 | 机型 / 地区 |
| 关于 | 版本更新（走 GitHub Release，自动下载并拉起安装器）、容器占用、崩溃记录 |

> 伪造在容器进程启动时安装；切换开关后重新进入容器内的应用即生效。

---

## 三、面向开发者：怎么 Build

### 环境

| 需要 | 版本 |
|---|---|
| JDK | 17 |
| Android SDK | `compileSdk 37`（`minSdk 26`） |
| NDK | `28.1.13356709` |
| CMake | `3.22.1` |
| Gradle | 用仓库自带的 wrapper（9.6.0） |

SDK 路径由 `local.properties` 的 `sdk.dir` 指定（Android Studio 会自动写）。NDK 用 `sdkmanager "ndk;28.1.13356709"` 装即可——仓库不再硬编码本机路径。

### 命令

```bash
git clone https://github.com/tonysmith1sme/OpenGBox.git
cd OpenGBox/OpenGBox-app

# 单元测试（JVM，不需要设备）
./gradlew :core:testDebugUnitTest

# debug 包
./gradlew :app:assembleDebug
#   → app/build/outputs/apk/debug/app-debug.apk

# release 包（默认未签名）
./gradlew :app:assembleRelease
#   → app/build/outputs/apk/release/app-release-unsigned.apk
```

Windows 上把 `./gradlew` 换成 `gradlew.bat`。

### 可选：把 microG 内置进 APK

不内置时首次使用要在引导页装 microG；内置后开箱即用。内置包约 95 MB，**不入库**，需自己抓：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tools\fetch_bundled_presets.ps1
```

抓完再构建，APK 约 100 MB（脚本会按 `tools/preset.lock.json` 校验 sha256）。

### 发布签名（本地签，CI 不接触私钥）

发布包的私钥**只放在维护者本机**：仓库里不放 keystore，CI 也不读任何签名 secret。
CI 产出的是 `app-release-unsigned.apk`，签名与上传由维护者手工完成。

```powershell
# 1) 构建未签名包（或直接从 CI 的 Artifact 下载）
cd OpenGBox-app
./gradlew :app:assembleRelease
#   → app/build/outputs/apk/release/app-release-unsigned.apk

# 2) 本机签名（口令会以 SecureString 提示，不落在命令行历史里）
cd ..
powershell -NoProfile -ExecutionPolicy Bypass -File tools\sign-release.ps1 `
    -Apk OpenGBox-app\app\build\outputs\apk\release\app-release-unsigned.apk `
    -Keystore C:\keys\opengbox-release.jks -Alias opengbox
#   → <同目录>\signed\app-release-signed.apk + SHA256SUMS.txt
#   → 脚本会用 apksigner verify --print-certs 自检签名，并打印上传命令
```

Linux / macOS 用同一个脚本的 bash 版本：

```bash
./tools/sign-release.sh \
    --apk OpenGBox-app/app/build/outputs/apk/release/app-release-unsigned.apk \
    --keystore ~/keys/opengbox-release.jks --alias opengbox
```

```bash
# 3) 上传到 GitHub Release（draft 由 CI 在打 v* tag 时创建）
gh release upload v0.2.0 dist/app-release-signed.apk dist/SHA256SUMS.txt --clobber
```

三条纪律（`tools/sign-release.*` 的注释里也写着）：

- **keystore 与口令离线备份**：丢了就再也发不了同签名的新版本（用户无法覆盖升级）；
- **口令不要走命令行参数**：脚本用临时文件传给 `apksigner`，因为进程参数对同机其它用户可见；
- **仓库里不能出现签名材料**：`.gitignore` 排除 `*.jks / *.keystore / *.p12 / *.pfx`，CI 里另有一条检查，
  一旦 `git ls-files` 命中就直接 fail。

### CI

`.github/workflows/ci.yml`：**每次 push 自动构建**（也可在 Actions 页面手动触发）——
跑 `:core` 单测 → 构建 debug + release（均不签名）→ 生成 `SHA256SUMS.txt` →
把 APK 与校验和作为 Artifact 上传（保留 30 天）。

打 `v*` tag 时，CI 额外创建一个 **draft Release** 并把未签名产物挂上去：维护者下载 → 本地签名 →
上传签名后的 APK 与新的校验和 → 点发布。CI 产物**不含**内置 microG。

### 模块

| 模块 | 作用 |
|---|---|
| `:app` | Compose 界面（首页 / 设置 / 引导 / 关于） |
| `:core` | 容器引擎：组件代理、系统服务应答、native hook、存储与安装 |
| `:probe-guest` | 验证用的探针 APK（构造各种调用，配合 `ProbeActivity` 做 adb 验证） |

---

## 四、Credits

本项目**没有内置或复用 GBox（com.vlite）的代码**，它只作为逆向分析与行为对照的参考对象。

| 组件 | 用途 | 许可 |
|---|---|---|
| [microG](https://github.com/microg/GmsCore) | GMS 的开源替代实现，容器内跑的「Google 服务」 | Apache-2.0 |
| [ShadowHook](https://github.com/bytedance/bhook)（ByteDance） | arm / arm64 上的 inline hook（native 层拦截） | MIT |
| ShadowHook 内置的 [xdl](https://github.com/HexHive/xDL)、[lss](https://github.com/lemonade-codes/lss)、BSD 兼容层 | 符号解析 / 系统调用封装 | 见各子目录 |
| [AndroidX](https://developer.android.com/jetpack/androidx)、[Jetpack Compose](https://developer.android.com/jetpack/compose)、[Material 3](https://m3.material.io/) | 界面与基础组件 | Apache-2.0 |
| [Kotlin](https://kotlinlang.org/) | 开发语言 | Apache-2.0 |
| [org.json](https://github.com/stleary/JSON-java) | JSON 解析（单测也用它替身 android.jar 里的桩） | Public Domain |

设计文档、逆向笔记与路线图在 [`docs/`](docs/) 目录，项目整体许可见 [`LICENSE`](LICENSE)（Apache-2.0）。
