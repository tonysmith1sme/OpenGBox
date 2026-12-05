# 第四十三部分 GBox 的网络与 microG 做法（逆向纪要）

> 时间：2026-12-06
> 问答式记录：**GBox 的容器服务在网络部分和 microG 部分分别是怎么做的**。
> 所有结论都来自对 `GBox_1.8.4.02.apk`（6 dex，2505 个 entry）与它内置的
> `MG.apk`（com.google.android.gms 25.09.52-gbox，6 dex）的 dexdump 逆向，
> 不引用任何二手资料。

---

## 一、结论先行

| 维度 | GBox 的做法 | 我们当前的做法 |
|---|---|---|
| 网络隔离 | **不做网络隔离**。没有 iptables、没有 VpnService 建 tun、没有 per-app 代理 | 同样不做，但**伪造了 connectivity / wifi 的系统服务视图** |
| VPN 相关代码 | 只有一个**空壳** `ProxyVpnService extends VpnService`，零方法体 | 没有 |
| 网络状态伪造 | `com.vlite.sdk.client.hook.service.wifi.*` + `network_score.*`，挂在 AMS 服务代理上 | `ConnectivitySpoofer` + `NetworkIsolation`，同为服务代理 |
| 系统服务 Hook 框架 | `com.vlite.sdk.servicehook.i`（统一 dispatcher）+ `servicehook.a`（hook 描述） | 自有 `AmHook` + `FrameworkProxy` + `BinderTap` |
| microG 来源 | **改上游 microG 源码重编译**（4 个文件打补丁） | 直接用 GBox 改好的 MG.apk（不重编） |
| 环境判定 | `AppEnv`（`env` 字符串：`gbox`/`single`/`cjy`）+ `content://com.gbox.android.check_env` 反查 | 无（用 GBox 的 APK 就得提供这个 provider，否则它自己走 `check env failed`） |
| 完整性/合规 | DroidGuard **云机化**：向宿主取 `switch/jwt_token/service_url/token_exp` | 桩 Binder 伪造合规应答 + 让 microG 真实现回答 |
| Cronet | microG 自带 `libcronet.102.0.5005.125.so`，Play Store 自带 `libcronet.122.0.6238.3.so` | 同（各自 APK 自带的 .so） |

**一句话**：GBox 在网络这块**几乎没有做什么** —— 它既不做流量隔离，也不建 VPN，
只是把「网络状态查询」这类系统服务调用伪装得像真机，剩下的完全交给宿主进程的真实网络栈。
microG 那块则是**源码级改造**，而不是运行期 hook。

---

## 二、网络部分：GBox 到底做了什么

### 2.1 「VPN」是个空壳

清单里唯一的 VPN 声明：

```
com.vlite.sdk.extension.vpn.ProxyVpnService   (android:permission=BIND_VPN_SERVICE)
```

反编译它的全部内容：

```
Class descriptor : 'Lcom/vlite/sdk/extension/vpn/ProxyVpnService;'
Superclass       : 'Landroid/net/VpnService;'
Direct methods   :
  <init>()V  →  invoke-direct {v0}, Landroid/net/VpnService;.<init>:()V
Virtual methods  : (none)          ← 一个方法都没有
```

同包的 `vpn/a` 也是零方法，`vpn/b` 只有三个字段（`a:Z`、`b:String`、`c:String`）。

**没有任何 `VpnService.Builder` 引用**（全 6 个 dex 搜 `Landroid/net/VpnService$Builder;` 命中 0）。
也就是说：**这个 Service 从未建立 tun 接口、从未接管任何流量**。它只是清单里占了个名
（大概是申请 VPN 权限做"应用级代理"的菜单项，或历史遗留）。

### 2.2 真正的「网络」是系统服务 Hook

GBox 把网络相关的伪装全部放在 `com.vlite.sdk.client.hook.service` 下，分类如下
（dex4，258 个类）：

| 子包 | 类数 | 职责 |
|---|---|---|
| `am` | 6+ | ActivityManager / ActivityTaskManager |
| `pm` | 80+（`pm/a` 有 `$a`~`$z0` 共 50+ 内部类） | PackageManager 全套查询 |
| `app` | 35+（含 `InstrumentationLiteApp`） | Instrumentation / Application |
| `wifi` | 11 | WifiManager / ConnectivityManager |
| `system` | 4 | 通用 SystemService |
| `network_score` | 2 | Android 12+ 的 `NetworkScoreManager` |
| `credential` | — | CredentialManager |
| `recovery` | — | 崩溃恢复 |

挂载点是 `com.vlite.sdk.servicehook.i`：

```java
// i.q(String, a)          —— 按「方法签名 key」注册 hook
// i.d(String, String, Object[], boolean) -> long
//        —— 统一 dispatch：先查 hook 表，再 beforeInvokeMethod，再真正调用
```

`wifi/b` 的 `h()` 就是一次典型注册（反编译节选，字符串已过 `s(...)` 逐字符解密）：

```
new wifi/b$c(null)                                  // hook 回调
ViewConfiguration.getWindowTouchSlop() >> 8 + 17    // 仅用于生成一个混淆常量
wifi/b.s(..., "\484849\484850\484954...", args)     // 解密出方法名
servicehook.i.q(解密后的方法名, hook 对象)           // 注册
```

解密算法（`wifi/b.s` 反编译得到）：

```
for (i = 0; i < len; i++)
    c[i] = (char) ((src[i] + shift) - b.m)      // m = 98（静态常量）
再按 b.n 做字符串旋转
```

> 这套「字符 + 偏移 − 常量再旋转」和我们自己在容器里做过的事情是同一类手法，
> 只是 GBox 用得非常系统化：全部 258 个 hook 类的方法名都是这样算出来的。

### 2.3 网络状态伪造的具体字段

虽然方法名被混淆，从 `wifi/b` / `system/a` 的字段与调用可以确认它们针对的是
`WifiManager` / `ConnectivityManager` / `NetworkScoreManager` 那一批。
这和我们在 `ConnectivitySpoofer` 里做的事情**目的相同**（让 guest 看到"有网、Wi-Fi 连着、
默认网络可用"），但 GBox 走的是**统一 dispatcher + 方法签名 key**，
我们走的是**每个接口一个动态代理**。

### 2.4 结论：GBox 不隔离网络

- 没有 tun / VPN 数据面 ⇒ 容器内外的流量**走同一条真实链路**
- 没有 per-uid 的 iptables / eBPF 规则（清单里没有任何相关权限或 native 库）
- 唯一"隔离"是**视图层**：`WifiInfo` 的 SSID/MAC、`NetworkInfo` 的运营商、
  `NetworkCapabilities` 的计费状态被改写

这解释了为什么我们之前观察到「Play Store 的网络请求能真的发出去」——
GBox 的设计本来就不打算拦。

---

## 三、microG 部分：GBox 是改源码，不是 hook

### 3.1 规模与基线

| 项 | 值 |
|---|---|
| 基线 | microG GmsCore（Apache-2.0），`HEAD f686900c`，cronet `102.5005.125` |
| 产物 | `MG.apk` = `com.google.android.gms` 25.09.52-gbox-0920（6 dex，≈51MB） |
| 改动面 | 17,583 个源文件里**只有 4 个**出现宿主 ABI |
| 另有 | `MGC.apk` = `com.android.vending.mgc`（GBox 自制的商店壳） |

### 3.2 新增的环境抽象 `AppEnv`（上游没有这个类）

反编译确认它是个 Kotlin `object`：

```kotlin
object AppEnv {
    const val TAG = "AppEnv"
    var ENV: String = ""                 // "gbox" | "single" | "cjy"
    lateinit var appContext: Context

    fun init(env: String, context: Context) {
        ENV = env
        appContext = context.applicationContext
        if (isGbox()) checkContentResult(context)     // ← 关键
    }

    fun isGbox()  = ENV == "gbox"
    fun isCjy()   = ENV == "cjy"
    fun isSingle()= ENV == "single"
    fun isVirtual() = !isSingle()

    fun getHostAppPackageName(): String =
        if (isSingle() || isCjy()) "com.easy.abroad" else "com.gbox.android"
}
```

`checkContentResult` 是宿主的**运行期反查**：

```
ContentResolver.call(
    Uri.parse("content://com.gbox.android.check_env"),   // 或 com.easy.abroad.check_env
    "check_env",
    null,
    Bundle().apply { putString("who", "com.google.android.gms") }
) → Bundle{ platform, package_name, channel }
```

拿不到就 `Log.e("AppEnv", "check env failed. the platform is ...")`。

> **对我们的直接影响**：我们在容器日志里长期看到
> `AMS.getContentProvider 未命中：com.gbox.android.check_env（转发给系统）`。
> 这就是 `AppEnv.checkContentResult` 在找这个 provider。GBox 自己的宿主里有它；
> 我们仿制的容器没有，所以每次都会走到"未命中"。

### 3.3 `Constants` 的三处硬改

| 常量 | 上游 | GBox 版 |
|---|---|---|
| `GMS_VERSION_CODE` / `MAX_REFERENCE_VERSION` | `(BuildConfig.VERSION_CODE / 1000) * 1000` | **写死 `250952000`** |
| `GXX_PACKAGE_NAME` | 无 | `"com.gbox.android"` |
| `CJY_PACKAGE_NAME` | 无 | `"com.easy.abroad"` |
| 三条签名常量（`38918a45…` / `bd3242…` / `10321b…`） | — | **与上游完全一致** |

版本伪装是**构建期双写**：清单里 `250952077`，代码里 `250952000`（同族差 77），
用于骗过 `isGooglePlayServicesAvailable` 的区间判断。

### 3.4 DroidGuard 云机化（最大的一处改造）

上游 microG 的 DroidGuard 是**本地**跑 `droidguard.so`（或直接报不支持）。
GBox 把它改成向宿主要配置，再把请求转发到**云端真机**：

```java
// DroidGuardHandleImpl.initWithRequest()
1) HostAppConfigUtil 取 4 个配置：switch / jwt_token / service_url / token_exp
2) 若 switch 关闭 → 退回本地（或直接失败）
3) 若开启     → 用 jwt_token 请求 service_url，把 byte[] 结果直接回给调用方
```

反编译 `DroidGuardHandleImpl` 确认字段只有 `apiClient` / `request` / `handle` / `error`，
真正的网络路径在 `DroidGuardApiClient` 里。

> 为什么这么做：DroidGuard 的结果是 Google 判"这个设备是不是真机"的核心依据，
> 容器里本地算出来的结果必然和真机不一致。GBox 的解法是**把这道题外包给一台真机**。
> 这也是整个容器方案里唯一"必须联网到第三方"的环节。

### 3.5 microG 与容器的接触面

除 `AppEnv` 外，`ReportEvent` 用运行期 `hostAppPackageName`（而不是写死），
`Constants` 提供两个宿主包名常量。**没有任何 native hook、没有 inline hook、
没有 Xposed、没有 Zygote 注入** —— 全部是 Java/Kotlin 层改动 + 一次重编译。

这就是为什么我们直接拿 `MG.apk` 装进容器能跑起来：它本身不依赖宿主私有 ABI，
只依赖 `AppEnv` 里的那个 `check_env` provider（拿不到只是打条日志，不阻塞）。

---

## 四、和我们的实现对照（哪些已经对上，哪些没有）

| 项 | GBox | 我们 | 差距 |
|---|---|---|---|
| 系统服务 Hook 框架 | `servicehook.i` 统一 dispatcher | `AmHook` + `FrameworkProxy` | 等价（我们按接口代理，它按方法签名 key） |
| 网络状态伪造 | `wifi/*` hook | `ConnectivitySpoofer` | **已等价** |
| 网络流量隔离 | 无 | 无 | 一致（都不做） |
| VPN / tun | 空壳 | 无 | 一致（都不建） |
| microG 来源 | 改源码重编 | 直接用它的产物 | 我们省了重编，但要提供 `check_env` |
| `check_env` provider | 宿主真实提供 | **已补**（`SyntheticHostProviders`） | 已对齐 |
| 环境字符串 `env` | 宿主传入 `"gbox"` | 未传（走默认分支） | 需要确认 MG 的 `AppEnv.init` 调用点 |
| DroidGuard | 云端真机 | 未打通 | 不影响首页（只影响完整性校验） |
| 版本常量 | 构建期写死 | 继承它的产物 | 一致 |

### 已补的 `check_env` provider

新增 `SyntheticHostProviders`（`core/.../virtualservice/SyntheticHostProviders.kt`），
在 `CrossAppProviderBootstrap.ensure` 里优先尝试：authority 以 `.check_env` 结尾时，
由容器合成一个 `ContentProvider` 应答：

```
call("check_env") → Bundle {
    platform     = "android"
    package_name = <authority 前缀，即 com.gbox.android / com.easy.abroad>
    channel      = ""
}
```

**验证**（同一次启动）：

| 指标 | 补之前 | 补之后 |
|---|---|---|
| `AppEnv: check env failed.` | 每次启动 1~3 次 | **0** |
| `AppEnv: the platform is ...` | 无 | `the platform is android, the package_name is com.gbox.android, the channel is ` |
| `is not related to packageName` | 0 | 0（无回归） |
| `Phenotype.API is not available` | 0 | 0（无回归） |

顺带确认了它**不阻塞**：反编译 `AppEnv.checkContentResult` 的异常表可以看到
整个调用被 `catch (Exception) → Log.w(TAG, "check env failed.")` 包住，
拿不到 provider 只是打日志，`AppEnv.CHANNEL` 保持默认值。

---

## 五、复现命令

```bash
# 1. 拆 GBox
python -c "import zipfile; zipfile.ZipFile('GBox_1.8.4.02.apk').extractall('out')"
# 2. dex -> 文本
for f in out/classes*.dex; do dexdump -d "$f" > "$f.txt"; done
# 3. 本仓库自带的查询工具
python tools/dex_methods.py out/classes4.dex.txt 'Lcom/vlite/sdk/servicehook/i;'
python tools/dex_body.py    out/classes4.dex.txt 'Lcom/vlite/sdk/client/hook/service/wifi/b;' h
python tools/dex_methods.py out/classes.dex.txt  'Lcom/google/android/gms/common/utils/AppEnv;'
python tools/dex_body.py    out/classes.dex.txt  'Lcom/google/android/gms/common/utils/AppEnv;' init
```
