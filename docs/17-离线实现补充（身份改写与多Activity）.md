# 第十七部分 离线可完成部分的实现（身份改写 / 回调注入 / 多 Activity）

> 时间：2026-11-29
> 前提：真机暂时断开（`adb devices` 为空），因此本轮**只做不需要设备验证**的部分：
> 协议层、身份层、框架 Hook 层、构建产物与单测。所有真机结论仍以第十六部分为准。
> 本文记录"做了什么、为什么只能这么做、下一轮真机怎么验"。

---

## 1 本轮完成清单

| 编号 | 内容 | 状态 | 验收方式 |
|---|---|---|---|
| C1 | 离线 AIDL/Parcel 解析器（确定性定位 binder、结构化 dump、原位改写） | ✅ | 9 个单测 |
| C2 | Binder 身份：入站 `uid<<32|pid` 视图 + 出站请求体自洽化 | ✅ | 6 个单测 + 编译期集成 |
| C3 | 完整性回包：形状注册表 + 回调注入 | ✅ | 5 个单测 |
| C4 | GMS broker 网关（`IGmsServiceBroker.getService`） | ✅ | 6 个单测 |
| C5 | hidden API 层 + AM/ATMS 代理 + 意图路由 | ✅ | 5 个单测（路由） |
| C6 | 多 Activity：容器页栈、原始 Intent 还原、返回键交给 guest | ✅ | 5 个单测 + 编译期集成 |
| C7 | 双 ABI（arm64-v8a + armeabi-v7a） | ✅ | CMake 两种架构编译通过 |
| C8 | 发布包瘦身（R8 + 资源压缩 + 符号剥离） | ✅ | 24.88 MB → **2.15 MB** |
| C9 | microG 资产选择与版本比较 | ✅ | 6 个单测 |
| C10 | 账号服务注入（guest 的 `AccountManager` 能看到账号） | ✅ | 6 个单测 |

单测总数：**56**（此前 18），全部 JVM 可跑，`./gradlew :core:testDebugUnitTest`。

---

## 2 出站身份：为什么"伪造"不成立，只能"自洽"

第十六部分记录的现象：Play Integrity 直通时收到
`IntegrityServiceException: -7 APP_UID_MISMATCH`。

要理解这条错误为什么修不掉"伪造"，必须分清两个方向：

| 方向 | 由谁决定 | 我们能否改 |
|---|---|---|
| **入站**（GMS/Play 商店回看调用方） | 内核在 `binder_transaction` 里按**发包进程的 credentials** 填 `sender_euid/sender_pid` | ❌ 用户态无法伪造（内核覆盖用户态写入的该字段） |
| **出站请求体**（parcel 里自带的包名/uid） | 客户端代码自己写 | ✅ 可以任意改 |

所以容器里跑 guest 时，服务端看到的调用方**永远是容器进程自己**。请求体里如果带着
"guest 自述的身份"（容器给 guest 分配的 `virtualUid`、guest 包名），就必然与服务端看到的
事实冲突 —— 这正是 `APP_UID_MISMATCH` 的来源。

因此本项目的做法是**自洽化**而不是伪造：

```
guest 视角（容器内）： GuestPackageManager 告诉它 uid = virtualUid = 10000+slot
                      ↓ 代码路径：SDK 把 virtualUid/包名写进请求
出站前（容器）：        ParcelRewriter 把这些值改成 宿主 uid / 宿主包名
                      ↓
服务端看到的：          getCallingUid() = 宿主 uid，请求体也写宿主 uid → 一致
```

实现拆分：

- **入站视图**：`IdentityScope.runAs(guestIdentity) { ... }`，在 `onTransact` 里把本线程的
  "当前调用方"换成 guest 的 `uid<<32|pid`（`Binder.clearCallingIdentity` / `restoreCallingIdentity`，
  与 GBox 的做法同构）。容器内任何读身份的代码（策略判断、日志、后续框架调用）都看到 guest。
- **出站自洽**：`RewritingBinder`（IBinder 包装）+ `ParcelRewriter`（纯字节层）。
  规则由 `IntegrityManager.rewriteRulesFor(guestPackage)` 生成：
  `virtualUid → Process.myUid()`、`guestPackage → hostPackage`（**仅等长时才改**）。

> ⚠️ 一个必须承认的边界：包名改写只在长度相同时生效。
> `com.tony.opengbox.probe`(23) 与 `com.tony.opengbox`(16) 不等长 → 不改。
> 想真正改写不等长包名，必须在**重建 parcel** 的层面做（重新 writeString 并整体重写后续偏移），
> 属于下一步；当前先保证"不破坏布局"这条底线。

**直通模式因此不再等于"不接管"**：只要开启自洽化（默认开），容器会自己 `bindService`
真实服务，再把 `RewritingBinder` 交给 guest —— 这是唯一能在 `transact` 前动手的位置。
若关闭自洽化，则完全退回"不接管"，零风险。

---

## 3 离线 AIDL 解析：为什么之前只能盲扫

第十六部分抓到的请求是一个 **752 字节的裸 parcel**，AIDL 定义不公开（Play Core 内部协议）。
在此之前，找回调 binder 的办法是"每 4 字节 `setDataPosition` + `readStrongBinder()`"，
问题有二：会错位；也可能把某个恰好非零的整数当成句柄。

Parcel 里 binder 对象的形态是 binder 驱动的 `flat_binder_object`（32 位 payload 恰好 16 字节）：

```c
struct flat_binder_object {
    uint32 type;                                  // 0x73622a85 'sb*' / 0x73682a85 'sh*' / 弱引用同理
    union { uintptr binder; uint32 handle; };     // 本地指针 / 远端句柄
    union { uintptr cookie; uint32 ref64; };
    uint32 flags;
};
```

`type` 是 4 个固定魔数之一，误判概率可以忽略，且 Parcel 里所有值都是 4 字节对齐——
于是定位变成**确定性**的：扫 4 字节步进，命中魔数即读 16 字节。

`AidlParcel` 提供：

| 能力 | 确定性 | 用途 |
|---|---|---|
| `binders(bytes)` | ✅ 精确 | 找回调 binder / broker 的 callback |
| `findInt(bytes, v)` | ✅ 精确 | 找 uid、错误码位置 |
| `string16At / strings16` | ⚠️ 启发式 | dump 可读结构（描述符、nonce） |
| `withInt / withString16SameLength` | ✅ | 生成改写副本（原数组不动，可回滚） |

字符串定位只能是启发式的原因写在代码注释里：一个值为 1 的 int32 后跟 `0x0042`
（下一个字符串长度的低两位）会被读成"长度 1 的 B"。`strings16` 用最小长度过滤，
**并且明确标注它不是确定性的**——抓协议时不要把字符串切分当成协议定义。

---

## 4 回调注入：把"未知 AIDL"变成"可尝试的形状表"

已知事实（真机）：请求是 `FLAG_ONEWAY`，payload 里带一个**本地强引用** binder
（guest 与容器同进程，所以回调是 local binder，`getInterfaceDescriptor()` 一定读得到）。

于是策略是：用确定性定位拿到 callback → 读它的描述符 → 按描述符选**形状尝试顺序**：

| 描述符特征 | 尝试顺序 |
|---|---|
| 含 `integrity` | `Bundle` → `parcelable(类名+Bundle)` → `token 字符串` → `错误码` |
| 含 `safetynet` | `Bundle` → `错误码` |
| 含 `droidguard` | `空快照(byte[0])` → `Bundle` |
| 读不到 | `Bundle` → `token 字符串` → `错误码` |

每个形状再试 code `1,2`，第一个 `transact` 返回 true 且不抛 `RemoteException` 即记为命中，
并把每次尝试写进 `files/trace/<pkg>-<time>.log`。**这不是猜协议，而是把"待验证的假设"
做成可枚举、可回放、可收敛的尝试集**：真机跑一次就能看到哪一行 `ok=true`。

策略对应的回包行为：

- `LOCAL_SHIM`：同步回合成 token（只对"检查非空"的应用有效）；
- `REMOTE_ATTEST`：`acquireTokenAsync` 走网络取真 token，回来后在主线程注入回调；
- `PASSTHROUGH` + 空快照（Play 商店 DroidGuard）：回 `byte[0]`，让上层得到"空 verdict"而不是"失败"。

---

## 5 GMS broker 网关

第十六部分的结论是：SafetyNet / DroidGuard / Auth 都绑到同一个 broker，
描述符统一为 `com.google.android.gms.common.internal.IGmsServiceBroker`，
真正要接管的是它的 `getService`。

`getService` 的布局是公开的 AIDL 签名，因此可以**严格顺序解析**：

```
String16  "com.google.android.gms.common.internal.IGmsServiceBroker"
int32     账号存在标志（1 → 后面跟 name + type 两个 String16）
int32     callingUid
int32     callingPid
String16  serviceName
binder    IGmsServiceCallbacks
```

解析不成立就返回 null 并放行——**宁可不动，也不乱回包**（假 binder 会让客户端在业务方法上崩）。

路由表按服务名后缀匹配（`integrity` / `safetynet` / `droidguard` / `auth`），
命中则通过 `onPostInitComplete(status, binder, null)` 回我们自己的桩；
未命中的服务回 `status = 8`（`SERVICE_INVALID`），让客户端走它自己的"服务不可用"分支。

---

## 6 多 Activity：唯一的挂点是 AM/ATMS

`GuestContext` 已经接管了 `Context.startActivity`，但 guest **Activity 内部**的
`Activity.startActivity()` 走的是：

```
Activity.startActivity → Instrumentation.execStartActivity(...)   ← 隐藏 API，SDK 里不可覆写
                       → ActivityTaskManager.getService().startActivity(...)  ← 接口方法
```

`execStartActivity` 拿不到就没法在 Java 层覆写，所以只能退一层：**换掉 AM 服务的缓存实例**。
guest 与容器同进程，因此它调 `ActivityTaskManager.getService()` 拿到的就是我们换过的代理。

三层实现：

1. **hidden API 层**（`HiddenApi`）：目标字段/接口都是 `@hide`。
   字段读写一律走 `sun.misc.Unsafe`（`putObject(base, offset, v)` 不经过反射访问检查），
   并尽力尝试 `VMRuntime.setHiddenApiExemptions`；**失败如实上报**，不假装成功。
2. **代理层**（`FrameworkProxy`）：`Proxy.newProxyInstance` over `IActivityTaskManager`（API 29+）
   或 `IActivityManager`（26–28），命中拦截则处理，其余 `method.invoke(real, ...)` 原样转发。
3. **路由层**（`GuestIntentRouter`，纯逻辑、可单测）：

| 意图 | 处理 |
|---|---|
| 目标是容器内应用 | 改写成 `ProxyActivity` 启动，带 guest 包名 + 目标组件 + 原始 Intent（`toUri` 序列化） |
| 目标是宿主自己 | **必须放行**（否则 ProxyActivity 自我递归） |
| 隐式意图（无 component） | 放行给系统（浏览器/商店），不猜是哪个 guest 发的 |
| 任意情况下的 `callingPackage` | 若等于 guest 包名 → 改成宿主包名，否则 AMS 直接拒绝 |

容器侧：`ProxyActivity` 读 `EXTRA_COMPONENT` / `EXTRA_ORIGINAL_URI`，
`Intent.parseUri` 还原后交给 `GuestActivityHost`，于是 guest 页面拿到的
action/data/extras 与它自己 `startActivity` 时一致；返回键先交给 guest 的
`onBackPressed`，guest 不消费才关掉本页 —— 这样多页就是真正的返回栈。

---

## 7 构建与产物

| 项 | 之前 | 现在 |
|---|---|---|
| ABI | arm64-v8a | arm64-v8a + **armeabi-v7a** |
| 发布包 | 无 release 配置 | R8 + 资源压缩 + `-Wl,-s` |
| `libopengbox-io.so` | 3.8 MB（含符号） | **443 KB**（arm64）/ 282 KB（arm32） |
| `app-release-unsigned.apk` | — | **2.15 MB** |
| `app-debug.apk` | 21.9 MB | 24.88 MB（双 ABI，保留符号，供真机抓协议） |

debug 包**故意不混淆**：真机排查依赖类名与行号；release 的 R8 规则在
`app/proguard-rules.pro`，把反射入口（hook / runtime / parcel / 生成的 PackageManager）全部 keep。

另外：release 构建会触发 lint 的 `ExpiredTargetSdkVersion`。`targetSdk = 28` 是本项目的
**刻意选择**（hidden API 放宽，与 GBox 一致），也不上架 Play，因此该检查被显式关闭。

---

## 8 单测分布（56 个）

| 文件 | 数量 | 覆盖 |
|---|---|---|
| `FormattersTest` | 4 | 体积/时间格式化 |
| `IntegrityTest` | 4 | 策略与扫描结论 |
| `GuestRuntimeTest` | 6 | 存储映射与路径 |
| `GmsResolverTest` | 4 | GMS 应答层包状态 |
| `AidlParcelTest` | 9 | binder 定位、误判防护、改写与编码自洽 |
| `IntegrityClosureTest` | 12 | 身份改写规则、binder 槽位保护、回包形状、broker 布局与路由 |
| `GuestIntentRouterTest` | 5 | 多 Activity 路由决策 |
| `AssetSelectorTest` | 6 | microG 资产打分与版本比较 |
| `AccountQueryTest` | 6 | 账号查询参数下标（错了就"注入成功但看不到账号"） |

设计原则：**凡是能变成纯函数的都抽成纯函数**（`AidlParcel` / `ParcelRewriter` /
`CallbackProtocol` / `BrokerRequest` / `GuestIntentRouter` / `AssetSelector`），
真机只剩"把参数接上去"这一层薄胶水。

---

## 9 账号服务注入（T5.1）

`AccountBridge`（M4）只打通了**数据面**：宿主自己能列出 `com.google` 账号、能代取 token。
但 guest 调 `AccountManager.getAccountsByType("com.google")` 走的是系统的 `account` 服务，
拿到的仍是空结果 —— 于是出现"账号桥就绪，但应用里看不到账号"。

关键差异：`AccountManager.get(context)` **每次**都从 `ServiceManager.getService("account")` 取服务
（不像 PM/AM 有静态缓存），所以只要把 `ServiceManager.sCache["account"]` 换掉，
guest 之后的所有账号调用都会落到我们这里。

`BinderTap` 是这个能力的通用底座：

| 情况 | 行为 |
|---|---|
| 我们接管的 code（`getAccounts*`） | 自己回包：`writeNoException` + `writeTypedArray(Account[], 0)` |
| 其它 code（加账号/取 token/删账号…） | **同一个 parcel 原样透传**给真实 binder |

透传是安全的：接口描述符与参数布局完全一致，`transact` 只是换了个接收者。
这样既不用实现几百个方法，也不会改变其它账号行为。

`TRANSACTION_*` 的具体数字**不写死**：运行期从 `android.accounts.IAccountManager$Stub`
的静态字段读（`HiddenApi.getStaticInt`，走 `Unsafe.getInt`），因此跨 Android 版本不需要改代码。

参数下标是最容易错的地方（各方法顺序不同）：

| 方法 | 账号类型所在位置 |
|---|---|
| `getAccountsAsUser(accountType, userId, opPackageName)` | 第 1 个字符串 |
| `getAccountsForPackage(packageName, uid, accountType)` | 第 3 个字符串 |
| `getAccountsByTypeForPackage(type, packageName, opPackageName)` | 第 1 个字符串 |
| `getAccounts(accountType, opPackageName)` | 第 1 个字符串 |

下标错了的表现是"注入成功但返回 0 个账号"，在真机上极难定位，
所以这段判断被抽成纯函数 `AccountQuery` 并钉了 6 个单测。

---

## 10 下一轮真机验证清单

> 手机插回来后按顺序执行；每一步都给"期望日志"，判读标准写在后面。

```powershell
# 0) 构建 + 安装（debug：保留符号，抓协议靠它）
cd E:\OpenGBox\OpenGBox-app
$env:JAVA_HOME='E:\OpenGBox\.tools\jdk-17.0.21.1+2'
.\gradlew.bat :app:assembleDebug :probe-guest:assembleDebug --no-daemon
adb install -r -g app\build\outputs\apk\debug\app-debug.apk
adb logcat -c; adb logcat -s OpenGBoxTrace OpenGBoxProbeGuest
```

| # | 动作 | 期望日志 | 判读 |
|---|---|---|---|
| 1 | 设置页点「框架 Hook（多页面跳转）」 | `framework hook installed=true target=ATMS` | 若 `installed=false`：看 `note` 是"Unsafe 不可用"还是"反射被拒"，后者说明 hidden API 需要 native 侧补充 |
| 2 | 启动容器内应用 | `hook: ATMS 已接管（android.os.BinderProxy）` | 拿到的是 BinderProxy 说明换的确实是远端服务代理 |
| 3 | 在 guest 里点一个二级页面 | `ATMS.startActivity 容器跳转：<pkg>/<Activity> → ProxyActivity` | 出现即路由生效；随后应看到新页 `原始 Intent 已还原` |
| 4 | 返回键 | 页面回退而非直接退出 | 说明返回栈正确 |
| 5 | 跑 probe-guest 的 Integrity 请求 | `stub parcel:` 之后是结构化 dump（含 `str16` 与 `LOCAL_STRONG`） | 这次 dump 会直接给出协议字段顺序，用来定 shape |
| 6 | 同上 | `callback desc=...integrity...Callback offset=NNN` | offset 不应等于之前盲扫的猜测值；记录它 |
| 7 | 同上 | `callback bundle code=1 ok=true` | 若全为 `ok=false`/异常，把整段 `files/trace/*.log` 取回来，按实际形状补一个枚举 |
| 8 | 直通 + 自洽化开启 | `身份改写：int@0x... 10000→10123` / `bind forwarded` | 若出现 `-7` 仍在，说明 mismatch 不来自请求体字段，需按第 5 步的真实 dump 再定位 |
| 9 | SafetyNet/DroidGuard 类应用 | `broker getService svc=... → 容器桩` + `broker reply status=0` | `status=8` 表示该服务名不在路由表，需补后缀 |
| 10 | guest 里调 `AccountManager.getAccountsByType("com.google")` | `account 服务已注入：...` + `account.getAccountsAsUser 请求 type=com.google → 返回 N 个` | 注入成功但 N=0：多半是参数下标问题（对比 §9 的表）；若日志里没有这一行，说明客户端走的是别的 code |

取日志：

```powershell
adb shell run-as com.tony.opengbox ls files/trace
adb shell run-as com.tony.opengbox cat files/trace/<pkg>-<time>.log > trace.txt
```

---

## 11 已知限制

1. **包名改写受长度限制**：不等长包名不改（见 §2）。要做完整改写需重建 parcel。
2. **`startActivityForResult` 未打通**：AM 代理转发的代理页拿不到 guest 的 `requestCode` 返回值；
   guest 的 `onActivityResult` 暂时不会被调用。
3. **IM 通知/Service/Provider 仍未接管**：`startService`/`bindService`（非完整性）/
   `ContentProvider` 的容器化属于 M3.6，不在本轮。
4. **hidden API 依赖 Unsafe**：若某机型把 `sun.misc.Unsafe` 也收走，Hook 会明确失败并退回单页模式
   （`ProxyActivity` 会把 `hook.note` 打在诊断页上，便于用户上报）。
5. **release 包未经真机验证**：R8 规则是保守配置，但首次真机验证请用 debug 包。
6. **`getHistoricalProcessExitReasons` 类特权调用**仍会失败（需要 PMS/AM 应答层扩展）。

---

## 12 代码地图

| 文件 | 职责 |
|---|---|
| `core/integrity/parcel/AidlParcel.kt` | 纯字节 parcel 解析/改写 |
| `core/integrity/IntegrityIdentity.kt` | `BinderIdentity`、`RewriteRules`、`RewritePlan`、`ParcelRewriter` |
| `core/integrity/BinderBridge.kt` | `IdentityScope`、`ParcelPatch`、`RewritingBinder`、`IntegrityForwarder` |
| `core/integrity/IntegrityCallback.kt` | 回包形状注册表 + 注入器 |
| `core/integrity/IntegrityBindInterceptor.kt` | bindService 分流（直通中间人 / 桩 / broker） |
| `core/gms/BrokerGateway.kt` | `BrokerRequest` 解析、`BrokerTable` 路由、`GmsBrokerStub` |
| `core/hook/HiddenApi.kt` | Unsafe 字段读写 + 豁免尝试 + 动态代理 |
| `core/hook/AmHook.kt` | AM/ATMS 单例替换与 startActivity 改写 |
| `core/hook/GuestIntentRouter.kt` | 纯逻辑意图路由 |
| `core/runtime/ProxyActivity.kt` | 容器页：Hook 安装、组件指定、原始 Intent 还原、返回栈 |
| `core/preset/AssetSelector.kt` | microG 资产打分与版本比较 |
| `core/src/test/java/.../AidlParcelTest.kt` 等 8 个 | 51 个单测 |

---

## 13 小结

本轮把"不需要手机就能推进的部分"推进到了尽头：

- **协议层**从"盲扫 + 猜"变成"确定性定位 + 结构化 dump + 可枚举回包形状"；
- **身份层**从"想伪造"变成"承认内核盖章、只做自洽化"，并把这条边界写进文档；
- **多 Activity** 的挂点从"找不到"变成"换 AM 缓存实例"，路由规则可单测；
- **产物**从 24.9 MB 降到 2.15 MB，且 arm32 可用。

剩下的都必须在真机上收口：第 9 节的 9 个验证点，就是下一轮的验收清单。
