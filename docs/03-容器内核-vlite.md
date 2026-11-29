# 03 容器内核 vlite

> 对象：`com.vlite.sdk`（约 3,000 类）+ `libvlitecore32/64.so` + `libloader` + `libpreload`。
> 结论先行：它是一个**进程级容器**（VirtualApp 同代技术），核心是“组件代理 + 系统服务 Hook + native 路径重定向 + 身份伪造”四件事；GBox 在此之上加了 `gms/` 与账号桥（见 04）。

---

## 1. 启动与初始化

### 1.1 门面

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

### 1.2 配置对象

| 类 | 内容 |
|---|---|
| `com.vlite.sdk.model.ConfigurationContext` | 容器全局配置（由宿主构造后传入，`a.B(ConfigurationContext, boolean)`） |
| `com.vlite.sdk.model.PackageConfiguration` | 单个虚拟包的安装配置（`a.P()`） |
| `com.vlite.sdk.model.DeviceEnvInfo` | 设备环境信息（`a.A(DeviceEnvInfo, boolean)` → `client/customservice/device/a.d().e(...)`） |
| `com.vlite.sdk.compat.LiteCompatibility` | 兼容开关（行为降级），带 `BehaviorChangeDelegate` / `Callbacks` |

### 1.3 native 库加载（有意思的细节）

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

## 2. 安装模型

| 概念 | 实现 |
|---|---|
| 虚拟包 | 不调用系统 `pm install`；只在容器登记表里记录（`package.ini`/json 式），dex 从 `base.apk` 直接加载 |
| 虚拟 uid | 从 10000 起分配，仅用于 `getCallingUid`/Binder 身份伪造，不是 Linux uid |
| 虚拟数据目录 | `/data/data/<host>/virtual|container/users/<userId>/<pkg>/…`（具体目录名见 03 §7 与 04 证据） |
| 多用户 | `userId` 维度隔离：同包在不同 user 下各有独立数据与 uid |
| 槽位 | 运行期把 `(userId, pkg)` 绑定到 `:vlapp0X` 进程与一组 Stub 组件 |

实际安装入口（宿主侧）是 `a.J(pkg, UnInstallConfig)`（卸载）与门面里对应的安装方法，均转发到 `p000.c0.h0()`（安装服务）。安装服务负责：解析 APK（含 splits）、校验签名、解压 so、写登记、分配 uid。

---

## 3. 组件代理（核心机制）

### 3.1 Stub 家族（Manifest 里写死）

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

### 3.2 组件重定向

| 虚拟组件 | 宿主替身 | 关键点 |
|---|---|---|
| Activity | `ActivityNN` + 形态变体 | Intent 里塞入真实 ComponentName，启动后由客户端还原 |
| Service | `ServiceNN` / `ForegroundServiceNN` | `bindService` 返回的 Binder 需要包一层（见 04 的 Binder 身份改写） |
| ContentProvider | `ContentProviderNN` + `ContentProviderProxy` | Provider 的 `query/insert/...` 转发到虚拟 Provider 实现 |
| BroadcastReceiver | 动态注册 + `PendingReceiverProxyStub` | 静态广播需要容器代收再分发 |
| PendingIntent | `PendingActivityProxyStub` / `PendingServiceProxyStub` / `PendingReceiverProxyStub` | 虚拟 App 的 PendingIntent 换成宿主的，触发时再还原 |
| JobService | `ProxyJobService` / `JobServiceProxyStub` | JobScheduler 任务虚拟化 |
| 通知监听 | `NotificationServiceStub` | 容器统一管理通知 |

### 3.3 类加载与生命周期

- `com.vlite.sdk.application.InstrumentationProxy` 实现 `Instrumentation` 的**全量委托**（`callActivityOnCreate/Pause/Resume/Stop/Destroy/NewIntent/SaveInstanceState/...`，逐个转发给 `this.a`）。
- `com.vlite.sdk.client.hook.service.app.InstrumentationLiteApp`（49 KB）覆盖 `execStartActivity`（从字符串 `execStartActivity` 可证），负责把“启动虚拟组件的请求”改写成“启动宿主 Stub 的请求”。
- `com.vlite.sdk.client.hook.service.app.b`（51 KB）与 `g`（20 KB）负责替换 `ActivityThread.mInstrumentation` / `mMainThread` 等字段（`context/i.java` 里出现 `mMainThread`、`mPackageInfo`、`sPackageInfoCache`、`sApplicationInfoCache` 等字段名字符串，说明是**反射替换 + 缓存伪造**）。
- `p000.v2` / `p000.d4` 里出现 `DexClassLoader`/`PathClassLoader` 构造，说明虚拟 App 的 dex 由容器用自己的 ClassLoader 加载。

### 3.4 Context/资源伪造

`com.vlite.sdk.context.*`（47 个类）+ `context/systemservice/*`（20+ 个）负责：

- `getPackageName/getOpPackageName` → 虚拟包名
- `getFilesDir/getCacheDir/getDir/getDatabasePath` → 虚拟目录
- `getResources/getAssets/getTheme` → 虚拟包资源（`Resources` 由 `AssetManager.addAssetPath` 注入虚拟 APK）
- `getSystemService(...)` → 返回包装后的系统服务（Hook 入口）
- `getPackageManager()` → 返回 `pm` Hook 后的 PM

---

## 4. 系统服务 Hook

### 4.1 通用框架（`com.vlite.sdk.servicehook`）

```java
public class a {                                   // InvocationHandler 基类
    public Object a(Object obj, Method m, Object[] args) { ... }   // 统一入口：先 d() 前置，再原调用，再 g() 后置
    public boolean d(Object o, Method m, Object[] a, h result) {...} // 前置拦截：可改写 args / 直接返回
    public Object g(Object o, Method m, Object[] a, Object ret) {...} // 后置拦截：可改写返回值
}
public final class h { Object a; Throwable b; }     // 结果容器（值或异常）
```

配套：`servicehook/utils/*`（Binder 包装/解包）、`servicehook/media/*`（MediaSession 代理）。

### 4.2 七组 Hook（`client/hook/service/`）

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

### 4.3 典型改写手法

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

## 5. native 层（libvlitecore）

### 5.1 技术选型

- **ByteHook（`bhook`）** 做内联 Hook：导出符号 `bytehook_init/bytehook_hook_single/bytehook_hook_all/bytehook_unhook/bh_core_*`、`bytesig_*`（信号页保护）。
- 依赖 `liblog/libm/libdl/libc`，导入 `mprotect/mmap/dl_iterate_phdr/android_dlopen_ext/__system_property_get/prctl`。
- `libloader32/64.so`（64 KB）：极简 ELF，导入 `__libc_init/dlopen/dlsym/getenv/__register_atfork` → **在目标进程被 dlopen 前抢先执行**的加载器。
- `assets/libpreload32/64.so`（120/176 KB）：预加载载荷，导入 `_start_thread/_syscall`，无 JNI 导出 → 纯 C 运行的注入体。

### 5.2 Java 侧 native API 全表（`com.vlite.sdk.jni.Native`）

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

### 5.3 `NativeCallback.getMkArtMtd()`

```java
public static long getMkArtMtd() {
    return reflect.m.getLongField(reflect.m.findMethodBestMatchNotAuto(Native.class, "mark", new Class[0]), "artMethod");
}
```

用途：把 `Native.mark()` 的 `ArtMethod*` 交给 native，native 在该方法上做 inline hook —— 这是“Java 方法 native hook”的入口（可绕过 Java 层 Hook 框架被检测的问题）。

---

## 6. 隔离模型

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

## 7. 兼容层

`com.vlite.sdk.compat`（21 个类）+ `LiteCompatibility`：

- ROM 判定：`compat/c.java` 里出现 `harmony`、`flyme`、`samsung`、`getOsBrand` → 针对鸿蒙/Flyme/三星做行为降级。
- 版本分档：`p000.*` 中大量按 `Build.VERSION.SDK_INT` 分支（Android 5–15 全覆盖）。
- Hook 失败回滚：`client/hook/service/recovery/a.java`。

---

## 8. 复刻取舍（本章最重要的一段）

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

## 9. 逐行核对的补充细节（可直接指导实现）

以下来自对 `p000/j1.java`、`client/k.java`、`servicehook/e.java`、`proxy/*` 的逐行核对，均为已证实：

### 9.1 SDK 身份与初始化

| 项 | 值 |
|---|---|
| SDK 版本 | `versionCode=110112409`、`versionName="1.1.0-beta11-gbox-24.09"`（`com/vlite/sdk/b.java`） |
| 初始化入口 | `BaseMainApplication.attachBaseContext()` → `com.vlite.sdk.i.o(base, …)`；`onCreate()` → `i.s(this)` |
| 门面方法 | `i.o/s/c/e/n/j/h/r`（`i` 才是 SDK 门面；`c` 是 112 方法的契约接口，`g` 抽象基类，`a` 客户端实现，`f` 服务端实现） |
| 代码规模 | `com/vlite/**` 共 **1021 个 java 文件** |

### 9.2 进程判定与槽位编码

```java
// context/i.s()：4 位 flag 判进程
1 = 主进程；2 = 服务端进程；4 = 匹配 :vlapp[A-Fa-f0-9]+$；0 = 未知
// proxy/e.java：一个 int 同时承载 userId 与 stub 序号
j(userId, idx) = userId * 100000 + (idx % 100000);
```

Manifest 声明了 **103 个进程名**（`com.gbox.android`、`:pushservice`、`:vlapp01..:vlapp64`）。

### 9.3 组件映射协议（Intent 里塞什么）

- 目标组件：`ComponentName.flattenToString()` 放进 **`Intent.type`**（不是 extra，避免被应用读取）。
- 其他参数：`ServiceInfo/ActivityInfo`、`intent`、`user_id`、`bind_key`、`conn(IServiceConnection)` 走 extra。
- action：`start_service` / `stop_service`。

### 9.4 进程引导与控制通道

```
:vlappXX 进程启动
  → StubContentProvider.call("_stub_init_process_")   // 回传 client binder
  → client.k.initClient(bundle)                       // 客户端初始化
  → "_stub_preheat_process_"                          // 仅预热（只上报 binder）
宿主侧控制通道（非 AIDL）：
  content://<host>.vlite.provider  →  call("connect_provider")  →  拿到 server/j 接口
```

### 9.5 Service 生命周期路径（精确到方法）

```
StubService.onBind()
  → 校验 getVirtualClientProcessName() 与 userId/conn
  → client.virtualservice.g.d 取/建 ServiceRecord
  → client.k.createService() 反射实例化 guest
  → setExtrasClassLoader
  → guest.onBind()
  → proxy/b.a() 或 gms.proxy.k 包装 Binder 返回
```

### 9.6 类加载：借宿主的 LoadedApk，而不是自己 new DexClassLoader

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

### 9.7 Hook 的安装方式（不是纯动态代理）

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

### 9.8 影子文件系统布局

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

### 9.9 自造 app_process 链

- `assets/libpreload64.so` 是 **AOSP `prelinker64`**（`.interp=/system/bin/linker64`、`.gnu_debuglink="prelinker64"`），只导入 `malloc/calloc/realloc/free`。
- `libloader64.so` 只有 `__PREINIT_ARRAY__/__INIT_ARRAY__/__FINI_ARRAY__` 导出 + `__libc_init/dlopen/dlsym/getenv`，**是 app_process 的形状**，且硬编码 `/data/data/com.gbox.android/vmb/libpreload64.so`。
- Java 侧 `context/n.a()` 把 assets 解压到 `<dataDir>/vmb/` 并 `setExecutable(true)`，仅服务端进程调用。

### 9.10 设备信息模型

`model/DeviceEnvInfo` 字段：`androidId / deviceId / serialNo / wifiMac / bluetoothMac / iccId / systemProperties / buildFields / defaultWebViewUserAgent`。
GBox 通过 `DeviceOverrideImpl`（宿主注入的 listener）填这些值 —— **这就是“机型/地区”设置最终落地的位置**。

### 9.11 配置双层

| 配置 | 字段（节选） |
|---|---|
| `ConfigurationContext` | `isolatedHost`、`useInternalSdcard`、`packageBlacklist/Whitelist`、`disableHostProviderAuthorities`、`ioRedirectRules`、`maxPreheatProcessCount`、`timelessAccountTypes`、`subscribeEventTypes`、`keepPackageSessionCache` |
| `PackageConfiguration` | 9 个扩展点类名（生命周期回调、Intent 拦截、通知拦截、设备覆盖、Provider 黑名单等） |

### 9.12 反检测能力（复刻时明确不抄）

`client/k.java:1350-1410` 对**按包名点名**的应用开启 `Native.setHookProcMaps(true)`（日志里出现 BPI / db / pwcc / rcbc / hanpass / postbank 等银行/支付包），用于隐藏 hook 痕迹、伪造 `/proc/self/maps`。
→ 这是 GBox 为了让**银行/支付类应用**不检测容器而做的对抗；OpenGBox 明令不实现（见 10 §3）。

---

## 10. 证据索引

| 结论 | 证据位置 |
|---|---|
| 门面与转发 | `.analysis/jadx/sources/com/vlite/sdk/a.java`、`c.java`、`g.java` |
| native 加载与 API | `com/vlite/sdk/jni/Native.java`（静态块 + 40 个 native 方法）、`NativeCallback.java` |
| Stub 家族 | `com/vlite/sdk/proxy/ComponentProxyStubs.java`、`i.java`、`StubService.java`；Manifest（见附录 A CSV） |
| Hook 框架 | `com/vlite/sdk/servicehook/a.java`、`h.java` |
| Hook 覆盖 | `client/hook/service/am/c.java`(303KB)、`pm/a.java`(168KB)、`app/InstrumentationLiteApp.java` |
| 兼容层 | `com/vlite/sdk/compat/LiteCompatibility.java`、`compat/c.java` |
| native 符号 | `libvlitecore64.so` 导出表（`bytehook_*`、`bh_*`、`bytesig_*`、`JNI_OnLoad`） |
