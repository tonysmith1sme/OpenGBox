# 14 反检测与 Integrity 处理：照搬 GBox 的实现

> 策略变更：本项目不再以开源合规性约束功能范围，直接对齐 GBox 的反检测与完整性校验处理方式。
> 本文给出 **GBox 原始做法 → OpenGBox 实现 → 当前状态** 的对照表，并标注哪些需要 native 才能生效。

---

## 1. GBox 的原始做法（有代码证据）

| # | GBox 机制 | 证据 |
|---|---|---|
| 1 | 按包名点名开启 Hook 痕迹隐藏：`Native.setHookProcMaps(true)`（日志里出现 BPI / db / pwcc / rcbc / hanpass / postbank 等银行/支付包） | `docs/03 §9.12`（`client/k.java:1350-1410`） |
| 2 | 伪造 `/proc/self/*`：`Native.mapPidSelfFile(name, boolean)` | `com/vlite/sdk/jni/Native.java` |
| 3 | 属性伪装：`addNativeProp(k,v)` / `addBlockedPropKey(k)` / `addAllowedPropKey(k)` | 同上 |
| 4 | 网络黑名单：`addBlockedInetAddress/6` 阻断内网探测 | 同上 |
| 5 | DroidGuard 云机化：`initWithRequest` 向宿主取 `{switch, jwt_token, service_url, token_exp}`，走远端拿 verdict，失败回落本地 | `docs/07 §3.1`（`DroidGuardHandleImpl`） |
| 6 | Play 商店 integrity 短路：`isGbox() && pkg==com.android.vending && flow∈{play_verdict_registry,pia_express}` → `snapshot()` 返回 `new byte[0]` | `docs/07 §3.2` |
| 7 | 权限伪造表：危险权限直接 `return 0`，短信族转问真机 | `docs/04 §2.3`（`permission/b.java`） |
| 8 | 包/版本伪装：GMS 三件套报假版本 + `FLAG_SYSTEM` | `docs/04 §4.1/§4.3` |

---

## 2. OpenGBox 的对应实现

| # | 我们的实现 | 文件 | 状态 |
|---|---|---|---|
| 1 | 按包点名的反检测开关（含银行/支付关键字自动命中） | `core/antidetect/AntiDetection.kt` | ✅ |
| 2 | `/proc/self` 伪造（maps 过滤 / cmdline 预留） | `cpp/io_redirect.cpp` | ✅ 已编译进 so（真机待验） |
| 3 | 属性覆盖/屏蔽（`__system_property_get`） | `cpp/prop_redirect.cpp` | ✅ 已编译进 so（真机待验） |
| 4 | 网络黑名单 | 规划（`NativeIo.addBlockedInetAddress`） | ⏳ |
| 5 | 远程代签（GBox 云机的等价物） | `IntegrityManager` + `RemoteAttestClient` | ✅ 客户端完成，协议回填待补 |
| 6 | **Play 商店空快照**：`DroidGuard` 绑定被拦截，`pkg==com.android.vending` 且开关开启时回 `ByteArray(0)` | `IntegrityBindInterceptor.kt` | ✅ |
| 7 | 权限伪造 | 规划（分流表已从 GBox 解出，见 docs/04 §2.3） | ⏳ 需 PMS/AM Hook |
| 8 | 版本/`FLAG_SYSTEM` 伪装 | 规划（`core/gmscompat`） | ⏳ 需 Hook |

> native 侧已落地：`libopengbox-io.so`（arm64-v8a）随 APK 打包，`NativeIo.ensureLoaded()` 在启动时会真正安装 Hook；
> 只有设备/模拟器验证尚未做（本机无虚拟化）。

### 2.1 关键实现片段（Play 商店空快照）

```kotlin
val emptySnapshot = api == IntegrityApi.DROIDGUARD &&
    anti?.playIntegrityEmptySnapshot == true &&
    guestPackage == PLAY_STORE_PACKAGE

if (emptySnapshot || api == IntegrityApi.DROIDGUARD) {
    reply.writeNoException()
    reply.writeByteArray(ByteArray(0))   // GBox 同款：空 verdict，而不是"失败"
    reply.writeInt(0)
}
```

### 2.2 反检测开关的"点名"语义

```kotlin
object AntiDetectTargets {
    val SENSITIVE_KEYWORDS = listOf(
        "bpi", "pwcc", "dbmobile", "rcbc", "hanpass", "postbank",
        "bank", "pay", "wallet", "secure", "guard",
    )
    fun matches(packageName: String) = SENSITIVE_KEYWORDS.any { packageName.lowercase().contains(it) }
}
```

命中后默认开启 `spoofProcSelf` 与 `forceEnabled`——与 GBox 对银行/支付包的处理一致；
其余应用默认只开 `hideHookTraces`。

### 2.3 生效链路

```
GuestActivityHost.start(app)
  ├─ NativeIo.ensureLoaded()                     // 未打包 so → UNAVAILABLE，继续启动
  ├─ NativeIo.applyRules(...)                    // IO 重定向规则
  ├─ AntiDetectStore.get(pkg) → AntiDetectApplier.apply(...)   // 反检测开关
  └─ GuestContext.bindService → IntegrityBindInterceptor       // Integrity / DroidGuard 拦截
        ├─ Play Store + 空快照 → ByteArray(0)
        ├─ 其它 + LOCAL_SHIM  → 合成 token
        └─ 其它 + REMOTE      → 远程代签（协议见 docs/12）
```

---

## 3. 仍未生效的部分（说清楚原因）

| 能力 | 阻塞点 |
|---|---|
| `/proc/self`、`maps`、属性、网络黑名单 | 必须 native（ByteHook）。当前 SDK 无 NDK/CMake，无法构建 `libopengbox-io.so`；JNI 声明已就位（`NativeIo`），so 一旦打包即生效 |
| DroidGuard 远端 verdict 的**协议级回填** | 需要真机抓 `IDroidGuardService` 的 transaction 与回调结构；当前桩返回空/占位 token |
| 权限伪造、`FLAG_SYSTEM`、包可见性 | 需要 PMS/AM 的 Binder Hook（M4），当前仅有表与文档 |
| `Activity.startActivity` 拦截 | `Instrumentation.execStartActivity` 是隐藏 API，SDK 不可 override；需框架级 Hook |

---

## 4. 与 GBox 的行为差异（仅剩的）

| 维度 | GBox | OpenGBox |
|---|---|---|
| 空快照触发 | 在 microG 源码里按 `isGbox()` 判断 | 在容器 `bindService` 层判断（不改 microG） |
| 云机 | 自家服务 | 用户自建端点（协议公开） |
| 开关粒度 | 宿主内写死包名 | 应用详情页可开关 + 关键字自动命中 |
| native | 自研 `libvlitecore` | `libopengbox-io`（待构建） |

---

## 5. 构建 native 的前置条件

```powershell
sdkmanager "ndk;27.2.12479018" "cmake;3.22.1"
# 然后按 docs/13 建 core/src/main/cpp 并接入 externalNativeBuild
```

so 打包后无需改 Java 代码：`NativeIo.ensureLoaded()` 会从 `UNAVAILABLE` 变为 `LOADED`，
反检测与 IO 重定向自动生效。
