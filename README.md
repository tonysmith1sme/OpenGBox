# OpenGBox

在没有 Google 服务（GMS）的 Android 设备上，以容器方式运行依赖 GMS 的应用。

不需要 root，不改系统，不往设备装任何额外组件 —— 全部跑在 OpenGBox 自己的进程空间里，卸载即清除。

Kotlin + Compose（Material 3） · Android 8.0+ · Apache-2.0
arm64-v8a / armeabi-v7a（inline hook）· x86_64（PLT/GOT hook，模拟器可跑）

## 能做什么

- **装应用**：文件选择器导入 APK，或「从本机添加」已安装的应用；支持 `.apks` / `.xapk` / `.apkm` / `.apkx`（含 xapk 的 OBB），同样支持同包名多开
- **跑应用**：宿主进程里承载 guest 的 Activity / Service / Provider，完整生命周期与返回栈，触摸、键盘、输入法三条通路都接到 guest 视图树
- **GMS 兼容**：内置 microG，首启自动装进容器；自检、设备注册、Google 账号登录（WebView 真实表单）全部在容器内完成
- **签名伪装**：容器内 GMS / Play Store 对外呈现 Google 官方证书，`GET_SIGNATURES` 与 `GET_SIGNING_CERTIFICATES` 两条查询路径都覆盖
- **反检测与伪装**：厂商属性成套伪装（华为/小米/OPPO/vivo，跟随宿主）、目录遍历隐藏、内网探测阻断、`/proc/self/cmdline` 伪造、frida 痕迹过滤
- **数据隔离**：`/data/data`、`/data/user/N`、`Android/{data,obb,media}`、`/sdcard` 等 32 条路径前缀映射到容器私有目录
- **商店**：引导页可一键装 Aurora Store（F-Droid）或 Play Store（APKMirror，受 Cloudflare 限制，见「已知边界」）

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

首次启动有四步引导：欢迎 → **权限** → 选商店（Play Store / Aurora / 自行导入 / 跳过）→ 开始使用。

权限这一步只做"提示 + 一键授予"，**不阻塞**：

| 权限 | 类型 | 不给会怎样 |
|---|---|---|
| 读取账号（`GET_ACCOUNTS`） | 运行时弹窗 | 容器内应用看不到设备上已有的 Google 账号 |
| 读取存储（`READ_EXTERNAL_STORAGE`，仅 API ≤ 32） | 运行时弹窗 | 只能走文件选择器导入 APK |
| 悬浮窗（`SYSTEM_ALERT_WINDOW`） | 跳系统设置 | 悬浮球与 guest 悬浮窗不可用 |
| 安装应用（`REQUEST_INSTALL_PACKAGES`） | 跳系统设置 | 应用内自更新无法拉起安装器 |
| 无障碍服务 | 跳系统设置 | 容器内应用收不到无障碍事件 |

从设置页返回时（`ON_RESUME`）会重新统计状态，已授予的项即时变绿；底部永远有「稍后再说」。

## 自更新

「设置 → 关于 → 版本更新 → 检查更新」直接查 GitHub Release：

```
GET https://api.github.com/repos/tonysmith1sme/OpenGBox/releases/latest
  → 比 tag 与本地 versionName（按数字段比较，v 前缀/预发布后缀不影响）
  → 有新版本：下载 assets 里的 APK（按本机 ABI 挑包）→ sha256/size 校验
  → 交给系统安装器（FileProvider content:// + REQUEST_INSTALL_PACKAGES）
```

几个刻意的取舍：

- **`/releases/latest` 只给正式版**。仓库还没有任何 Release 时它会返回 404 —— 这时再查 `/releases?per_page=5`：
  列表为空就如实回答「还没有发布任何 Release」，非空则用最新一条并标注是**预发布**版。
- **未认证 API 限流**（60 次/小时/IP）命中 403 时提示"稍后再试"，不伪装成"已是最新"。
- 首次安装需要系统允许"安装未知应用"：界面给「去授权」按钮，从设置页回来会自动续上安装。
- 下载落在 `cache/update/`（FileProvider 只暴露这一个目录），装完可点「清除安装包」回收。

## CI（GitHub Actions）

`.github/workflows/ci.yml`：**每次 push 自动构建**，也可在 Actions 页面手动触发（`workflow_dispatch`）。

```
单测（:core，JVM，不需要设备）
  → assembleDebug + assembleRelease
  → 收集到临时 dist/ 目录并改名
  → 上传为 Actions Artifact（保留 30 天）
```

产物命名（`<sha>` 是 7 位短提交）：

| 文件 | 说明 |
|---|---|
| `OpenGBox-<version>-debug-<sha>.apk` | 调试包，可直接安装（保留完整符号） |
| `OpenGBox-<version>-release-<sha>.apk` | release 包，**已用仓库 secrets 签名** |
| `OpenGBox-<version>-release-unsigned-<sha>.apk` | 没配签名 secrets 时的 release，安装前需自行签名 |

签名是可选的：在仓库 Settings → Secrets 里加下面四个，CI 就会产出可直接安装的 release 包。

| Secret | 含义 |
|---|---|
| `OPENGBOX_KEYSTORE_BASE64` | keystore 的 base64（`base64 -w0 release.keystore`） |
| `OPENGBOX_KEYSTORE_PASSWORD` | keystore 口令 |
| `OPENGBOX_KEY_ALIAS` | key 别名 |
| `OPENGBOX_KEY_PASSWORD` | key 口令（省略则用 keystore 口令） |

两个实现细节值得记一下：

- **`signingConfigs` 必须写在 `buildTypes` 之前**：`signingConfigs.create` 是执行到那一行才注册的，放后面 `findByName("ci")` 永远是 null（踩过一次，产物始终是 `-unsigned`）。
- 仓库里**不放 keystore**；`core/build.gradle.kts` 里的本机 `ndkPath` 也改成了"目录存在才用"，否则仓库里的 `E:/...` 绝对路径会让 Linux runner 直接失败。

本地等价命令：`cd OpenGBox-app && ./gradlew :core:testDebugUnitTest :app:assembleDebug :app:assembleRelease`。

**CI 产物不含内置 microG**：内置包（约 95 MB）由 `tools/fetch_bundled_presets.ps1` 抓取到
`core/src/main/assets/preset/`，而这个目录在 `.gitignore` 里（不入库），脚本本身也是 Windows PowerShell 专用。
所以 CI 出来的 APK 约 25 MB（首次使用需在引导页装 microG）；想要"开箱即用"的内置版，本地跑一次抓取脚本再构建即可。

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
  ├─ ServiceManager.sCache ← 通知/Tap 等服务的转发与观察
  └─ PackageManager       ← uid 伪值 + 签名伪装

libopengbox-io.so —— 两套后端，同一批调用点
  ├─ arm：ShadowHook inline hook（连 dlsym 直接调用一起拦）
  ├─ x86/x86_64：PLT/GOT 重定位 hook（改各 so 的跳转表，不碰指令）
  ├─ 路径重定向：open/stat/access/readlink + mkdir/rename/unlink/…
  ├─ 路径隐藏：readdir / readdir64 过滤条目
  ├─ 网络阻断：connect 命中 CIDR 黑名单直接 ECONNREFUSED
  ├─ 属性伪装：__system_property_get / find / read_callback 三个入口
  └─ /proc 伪造：maps 过滤 + cmdline 替换；getuid/geteuid 返回伪 uid
```

1200 个组件桩（12 族 × 100）预声明在 manifest 里，guest 的组件通过这些桩实例化 —— 绕过「guest 组件不在宿主 manifest」这一根本限制。每个应用落在独立 `:gN` 进程（64 个槽位），崩溃互不影响。

**位置 / 运营商 / WiFi / 存储伪造走的是另一条路**：这些管理器的服务字段都是非 SDK 成员，Android 9+ 的 hidden API 会把它们从 `getDeclaredFields()` 里过滤掉（API 35 实测只剩静态常量），改字段这条路走不通。改成把 `ServiceManager.sCache["location"/"phone"/"iphonesubinfo"/"wifi"/"storagestats"]` 换成一个 `Binder`，它的 `queryLocalInterface()` 直接返回 **AIDL 接口的动态代理** —— 客户端于是走进程内直调，我们按**方法名**伪造（`getLastLocation` / `getDeviceId` / `getScanResults` / `getTotalBytes`…），不再需要反解 transaction code；没覆盖到的方法原样转发真实服务。必须赶在任何 manager 被构造之前装（manager 在构造时就抓住 binder）。

一个容易踩的坑：AIDL 里有些列表方法返回的不是 `List` 而是 `ParceledListSlice`（wifi 模块还把它 repackage 到自己包名下），类型给错就是 `ClassCastException` —— 伪造层按**接口声明的返回类型**反射构造对象。

**通知的点击与按钮**不能直接复用 guest 的 PendingIntent：它指向系统里并不存在的 guest 组件，系统发送时什么都不会发生。所以 `AmHook` 在 **PendingIntent 创建阶段**（`IActivityManager.getIntentSenderWithFeature`）就把目标改写成容器页，原 Intent 通过 `EXTRA_ORIGINAL_URI` 带进容器 —— 点通知/点按钮都会回到容器，由 guest 自己处理那个 Intent。

**机型模板**改的是本进程的 `Build.*`（`static final` 字段用 Unsafe 直写）：只影响装 guest 的 `:gN` 进程，宿主界面不受影响；`Build.VERSION.SDK_INT/RELEASE` 刻意不动，避免框架里的版本分支错乱。

**SurfaceView 的画面不在 `View.draw` 里**（由 SurfaceFlinger 单独合成），而且 guest 窗口不在 WMS 里、SurfaceView 连 Surface 都建不起来。做法是把这些 SurfaceView **搬进宿主窗口**：原地留同尺寸占位（guest 布局不变），它自己挂到宿主的 overlay 层上——于是 Surface 正常创建、`lockCanvas` 可用、图层由系统合成。坐标每帧按占位 View 在 guest 树里的位置换算（搬走之后它自己的父链就不能用了）。

**通知渠道**要单独说一下：guest 调 `createNotificationChannel` 时，Android 14+ 已把 `TRANSACTION_*` 常量内联，未知 code 没有方法名可查。改成**按 parcel 内容识别**——这次调用的参数里有 `NotificationChannel` 对象（id 非空 + importance ∈ 0..5 是可靠的校验特征），逐个 4 字节偏移试探就能认出来；认出后吞掉调用（转发只会得到"包名与调用方不符"），把渠道定义留给发通知时在宿主侧重建。宿主自己的渠道创建必须放行（parcel 里出现本应用包名即视为自己人），否则会把自己的渠道吞掉、`notify` 报"渠道不存在"。

## 状态

在 Android 15（API 35）**x86_64 模拟器**上逐项验证过：

| 能力 | 状态 |
|---|---|
| 安装 / 启动 / 卸载 / 多开，四种容器格式 + OBB | ✅ |
| guest 界面渲染、Fragment 切换、多页面返回栈 | ✅ |
| 触摸、键盘、WebView 输入框 + IME | ✅ |
| microG 自检：服务、伴侣、**签名**三项全绿 | ✅ |
| Google 账号登录页 → WebView 真实表单 → token 落库 | ✅ |
| 内容提供者、uid 伪造、路径规则下发 | ✅ |
| 通知桥接管（5 个 transaction，API 35 上反解 code 表） | ✅ |
| 厂商属性伪装：`miui.code='14'`、`emui=''`、`selinux=''` | ✅ |
| 目录隐藏：隐藏前可见 → 隐藏后不可见，文件仍可 stat | ✅ |
| 网络阻断：同一个监听端口，拦截前后 errno 0 → 111 | ✅ |
| 位置伪造：guest 侧 `getLastKnownLocation` 返回假坐标（39.908722, 116.397499） | ✅ |
| 运营商伪造：服务层 `ITelephony.getDeviceId()` 返回派生 IMEI，运营商 46000 | ✅ |
| 前台服务：`startForeground` / `stopSelf` 不再打到 AMS（无 token 会崩） | ✅ 代码路径，等应用实测 |
| 画中画：容器页进小窗（`mLastReportedPictureInPictureMode=true`） | ✅ |
| 对话框形态：`windowIsFloating` 页面按居中卡片 + 遮罩渲染 | ✅ |
| 通知点击/按钮：`getIntentSender*` 改写后 PendingIntent 落到容器页 | ✅ 探针实测（"PendingIntent 改写 → 容器页（1 条）"） |
| WiFi 隔离：扫描结果 / 已保存网络返回空（`ParceledListSlice` 按接口返回类型构造） | ✅ |
| 存储伪造：`getTotalBytes/getFreeBytes` 报容器配额（实测 64 GiB / 63 GiB） | ✅ |
| 机型模板：10 个内置机型写入容器进程 `Build.*`（实测 Redmi K70 → `Build=Redmi/Xiaomi/23113RKC6C`） | ✅ |
| 崩溃治理：记录 + 按签名聚类 + TopN（实测 `IllegalStateException ×3`） | ✅ |
| SurfaceView 桥：视频/相机/游戏图层搬进宿主窗口（实测 `surfaceCreated=true`、画面可见、点击可穿透） | ✅ |
| 图层桥覆盖 TextureView（实测 `onSurfaceTextureAvailable`，画面可见） | ✅ |
| 网络状态隔离：抹掉 `extraInfo`(SSID)、网络枚举收敛到活动网络（实测 `extraInfo=空 网络数=1`） | ✅ |
| 剪贴板隔离：容器内独立剪贴板（实测 guest 进程 `binder=LocalInterfaceBinder`、宿主进程仍是 `BinderProxy`） | ✅ |
| 剪贴板跨进程共享：`A 应用复制 → B 应用粘贴`（实测两个槽位进程互相读到对方写的标记） | ✅ |
| 通知渠道透传：捕获 guest 渠道并按同参数在宿主重建（实测 `g:com.google.android.gms:chat` importance=4） | ✅ |

native 侧靠 PLT/GOT 后端在模拟器上真实验证，不再依赖真机。

**未验证的部分**：frida 的实际 maps 过滤（模拟器上造不出 frida 注入样本）、真实通知转发（只验到"接管成功"）、App Bundle 的 split 落盘（手上没有真实 split APK）。

## 已知边界

- **native hook 有两个后端**：arm 走 inline hook（能拦 `dlsym` 直接调用），x86/x86_64 走 PLT/GOT（只拦得到经 PLT 的调用，但足以覆盖绝大多数代码）
- **签名伪装在应答层**：改的是 `PackageManager` 的应答（`getPackageInfo` / `getPackageArchiveInfo` / `getInstalledPackages` / `checkSignatures` / `signingInfo`）。绕过 PM 直接读 APK 算签名的代码覆盖不到
- **`signingInfo` 依赖版本**：API 34+ 走新的四参构造，旧版本走反射 `SigningDetails`，后者未在旧系统实测
- **Integrity verdict 不可伪造**：判定由 Google 服务器签发，只能直通或远程真机代签
- **Play Store 下载受限**：APKMirror 有 Cloudflare，程序化请求一律 403，已降级为「用系统浏览器打开 + 自行导入」
- **microG 版 Play Store 没有商店界面**：入口页只做路由，真正的商店 UI 需要工作资料账号
- **`getpid`/`getppid` 未伪造**：只做 uid，避免破坏 binder 语义
- **SurfaceView 桥只搬 `SurfaceView` 与 `TextureView`**：两者都会从 guest 树移到宿主 overlay；
  一页多个图层、以及真实视频应用上的帧率/功耗还没实测过
- **网络状态隔离不伪造在线状态**：只抹掉 SSID 并收敛网络枚举；`getLinkProperties`（DNS/网段/接口名）
  与 `NetworkCapabilities` 的 transport 位没有安全伪造手段，仍转发真实值

## TODO

只列**不需要真机**就能推进的项。依赖 arm64 真机的部分（inline hook 实效、银行/支付类应用实测）不在此列。

**功能缺口**

- [ ] 系统服务隔离缺口：bluetooth / appops / shortcut 仍透传宿主真实数据 —— 功能可用，但隔离不彻底
      （WiFi 只隔离了扫描结果与已保存网络，**SSID/BSSID 仍来自宿主**；存储只改 `StorageStatsManager`，
      `StatFs` / `getUsableSpace()` 这类 native 查询仍是真实磁盘；网络只抹 SSID 与枚举，DNS/网段仍真实）
- [ ] 运营商层的一个残余：`TelephonyManager.getDeviceId()` 在无数据卡的模拟器上会先因
      `getDefaultDataSubscriptionId()` 抛异常而返回 null（服务层伪造是好的，见上表），
      真机/有卡环境不受影响；要彻底消掉得连 `isub` 一起伪造
- [ ] 通知按钮的语义：点击会带着原 action 的 Intent 回到容器页由应用处理，并在前台执行；
      要做到"后台静默执行"需要在容器内还原 Broadcast/Service 的送达语义
- [ ] 通知渠道的下一步：`deleteNotificationChannel(s)` / `getNotificationChannels` 的应答
      （前者转发仍会在系统侧失败），以及 `createNotificationChannels(列表)` 变体
- [ ] 崩溃治理的下一步：TopN 有了数据来源，但"按簇自动归因 + 修复回归"仍要靠基准应用集
- [ ] SurfaceView 桥的下一步：一页多个图层、真实视频应用上的帧率/功耗实测
- [ ] 网络/剪贴板的下一步：`getLinkProperties` 与 `NetworkCapabilities` 的安全伪造；
      剪贴板跨应用时 `content://` Uri 没有读权限传递（纯文本/Intent 正常），
      多开实例之间也还没有分组（目前所有容器应用共享一份剪贴板）
- [ ] 基准应用集从未跑过（`docs/09` 的退出标准还没有数据支撑）

**明确不做**

- **DroidGuard 云机化**：GBox 这块不是伪造本地结果，而是在**它自己的服务器**上跑真实 DroidGuard 流程，靠 JWT + 真机集群拿 verdict —— 属于商业运营资产，不实现
- **音频回调拦截**：JNI 签名复杂、收益不明

## 调试

`ProbeActivity` 提供 adb 直达入口，绕开 UI 做验证：

```bash
adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.import /data/local/tmp/app.apk
adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.launch com.android.vending
adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.inspect /data/local/tmp/app.xapk
adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.listAccounts 1
# 通知点击/按钮的前提：PendingIntent 是否被改写成容器页
adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.pendingintent com.google.android.gms
# 崩溃记录链路（写入 3 条同签名记录，设置页应显示 Top 1 · 共 3 条）
adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.crashrecord 1
```

容器日志：`adb shell run-as com.tony.opengbox cat files/diag/engine.log`

设置 →「容器引擎」页会实时显示框架 Hook、账号注入、通知桥、系统服务覆盖的状态。

## 开发

```bash
cd OpenGBox-app
./gradlew :core:testDebugUnitTest   # 单元测试（235 个）
./gradlew :app:assembleDebug        # 构建
```

提交规范：Conventional Commits（`feat` / `fix` / `refactor` / `docs` / `build` / `test` / `chore`）。

不分发 Google Play 商店本体，不做内置商店/应用分发，不做静默安装、账号池，不做任何形式的数据上报。

Apache License 2.0，见 [LICENSE](LICENSE)。
