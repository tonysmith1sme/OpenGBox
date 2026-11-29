# 第十八部分 内置 microG 与离线部署

> 时间：2026-11-29
> 起因：需要支持一类"**禁止安装外部 APK**"的环境——典型是华为鸿蒙 NEXT 上通过卓易通运行的
> Android 容器：用户既不能装 microG，也无法安装任何来源不明的包。
> 结论：把 microG **打进 OpenGBox 自己的 APK**，运行时解出来装进容器。
> 全程不经过系统 PackageManager，因此不受这类设备限制。

---

## 1 为什么这条路在容器模型下天然可行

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

## 2 用哪个变体：`-hw`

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

## 3 构建期：抓取 → 校验 → 生成清单

```powershell
# 首次构建前（或在 microG 升级后）
powershell -NoProfile -ExecutionPolicy Bypass -File tools\fetch_bundled_presets.ps1
# 强制重抓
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

## 4 运行期：解包 → 校验 → 装进容器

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

### 磁盘占用

| 时刻 | 占用 |
|---|---|
| 安装中（峰值） | 容器内 95 MB + 缓存副本 95 MB ≈ **190 MB** |
| 安装完成 | 容器内 95 MB（缓存已删） |

低存储设备上这是唯一需要留意的点，写进 §8 的限制里。

---

## 5 配套改造：guest 的 native 库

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

## 6 真机验证清单（下一轮）

| # | 动作 | 期望 |
|---|---|---|
| 1 | 打开 microG 组件页 | 顶部显示"本 APK 已内置 microG v0.3.18.252432"，两个内置卡片带版本/大小/sha256 前缀 |
| 2 | 点"从内置包装进容器" | 进度从 0→100，阶段文字依次为"解出内置包 → 校验通过，正在安装到容器 → 完成" |
| 3 | 同上 | 提示"已从内置包安装 microG Services…"；卡片里"容器内已装"变为 `0.3.18.252432` |
| 4 | 首页 GMS 状态 | 变成"已就绪"（`GmsEnvironment` 读到容器内的 `com.google.android.gms`） |
| 5 | 启动依赖 GMS 的应用 | 不再报"缺少 Google 服务"；日志里应出现 `guest native：5 个 .so（arm64-v8a）` |
| 6 | 再点一次安装 | 直接提示"容器里已有 … 无需重复安装"（不重复占空间） |
| 7 | 磁盘 | 设置页容器占用增加约 95 MB；`cacheDir/preset` 目录为空（副本已删） |

日志筛选：

```powershell
adb logcat -s OpenGBoxTrace | Select-String "内置|native|microG"
```

---

## 7 与在线下载的关系

两条路都保留：

- **内置（推荐）**：离线、零外部安装、可审计（sha256 锁定）；
- **在线**：`PresetManager.resolveLatest/download`，用 `AssetSelector` 打分选包，
  适合"想用最新版 microG 但不想重新打包"的用户。

内置与在线安装走同一个 `AppInstaller`，登记格式完全一致，所以可以互相覆盖升级。

---

## 8 已知限制

1. **不允许把 APK 装到系统**：本方案只把 microG 放进容器；想让系统级 GMS 生效仍需正常安装（本方案不涉及）。
2. **安装峰值磁盘 ≈ 190 MB**（两份 95 MB），低存储设备需留足空间。
3. **assets 不入库**：克隆仓库后必须跑一次抓取脚本，否则构建出来的是"无内置包"版本。
4. **microG 升级需重新抓取并更新 lock**：`preset.lock.json` 是唯一可信源，
   升级时必须同时改 version/sha256/size，否则构建期与运行期都会拒绝。
5. **x86 容器不支持**：guest native 库只按 arm64/armv7 解包（本项目只出这两种 ABI）。
6. 内置包不做任何修改与重签名：改动会破坏 microG 自身的签名相关行为，因此体积无法通过裁剪 ABI 优化。

---

## 9 代码地图

| 文件 | 职责 |
|---|---|
| `tools/preset.lock.json` | 版本 + sha256 + 大小 + 下载地址（唯一可信源，入库） |
| `tools/fetch_bundled_presets.ps1` | 抓取 / 校验 / 拷进 assets / 生成 index.json |
| `core/preset/BundledPresets.kt` | 清单解析、asset 解包与 sha256 校验 |
| `core/util/Hashes.kt` | sha256 / 边复制边算摘要 |
| `core/preset/PresetManager.kt` | `installBundled`：解包 → 安装 → 清理 |
| `core/runtime/GuestNativeLibs.kt` | guest APK 的 `.so` 解包与 ABI 选择 |
| `core/runtime/GuestLoader.kt` | `DexClassLoader` + librarySearchPath |
| `app/ui/preset/PresetScreen.kt` | 内置组件区块 UI |

---

## 10 小结

"设备禁止安装 APK"看起来是死路，但因为**容器从不依赖系统安装**，
只要把 microG 放进自己的 APK，这条路就通了。

代价是体积：release 从 2.16 MB 变成 97.2 MB（其中 95 MB 是 microG 本体）。
换来的是：在鸿蒙 NEXT + 卓易通这类环境里，用户点一下就能把 microG 装进容器，
不需要下载、不需要侧载、不需要任何"允许安装未知来源"的开关。
