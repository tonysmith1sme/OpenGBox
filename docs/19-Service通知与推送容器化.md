# 第十九部分 Service、通知与推送的容器化

> 时间：2026-11-29
> 目标：把 GBox 的"组件模型 + 通知 + `:pushservice`"这三块补上。
> 本轮完成 **Service 容器化**、**通知转发**、**推送网关（含华为通道判定）**；
> 多进程（`:vlappXX`）、Provider、快捷方式/角标仍在后面（见 §7）。

---

## 1 GBox 的对应事实（来自本项目逆向结论）

| GBox 侧 | 证据位置 | 作用 |
|---|---|---|
| `:pushservice` 进程 | docs/02 §2（103 个进程之一） | 华为推送 / 保活 |
| `NotificationServiceStub` | docs/03 §4（通知监听） | 容器统一管理通知 |
| `XAppNotificationInterceptor` | docs/06 §3（四个 listener 之一） | 宿主侧通知拦截扩展点 |
| HMS/AGC 资源 | docs/01 §1（`hmsrootcas.bks`、`agconnect-services.json`） | 华为生态接入 |
| microG 内嵌 `com.huawei.hms` | docs/07 §8（2,832 类） | 华为推送/地图链路 |
| 97 个系统服务 Hook | docs/03 §6 | 组件/通知/权限等都在这层 |

也就是说：**通知与推送在 GBox 里不是"顺带支持"，而是独立进程 + 独立 Hook 组件的功能**。
本轮按同样的分层补：Service 宿主 → 通知桥 → 推送网关。

---

## 2 Service 容器化

### 2.1 为什么必须先做

microG、推送 SDK、Common 库的能力几乎都挂在 Service 上：
`bindService` 拿到 Binder 才能调。容器只支持 Activity 时，
guest 的 `bindService(com.google.android.gms)` 会落到系统 → 组件不存在 → 失败。
**没有 Service，就没有 GMS 可用的任何一天。**

### 2.2 设计：一个包一份实例，Activity 与 Service 共享

新增 `GuestAppInstance` + `GuestAppRuntime`（缓存）：

```
GuestAppRuntime.get(app)
  ├── GuestStorage            （files/container/users/<id>/data/<pkg>）
  ├── GuestNativeLibs.Result  （lib/<abi>/*.so）
  ├── DekClassLoader          （librarySearchPath 指向上面）
  ├── Resources               （addAssetPath + Locale）
  ├── GuestPackageManager     （GMS 应答层）
  ├── IntegrityBindInterceptor（完整性拦截）
  └── ActiveRecord.Application（attachBaseContext + onCreate，**唯一**一份）
```

这样改造前存在的问题就消失了：以前 `Application` 是每个 Activity 现建一个，
同一个应用里静态字段/单例会分裂成两份；现在 Activity 与 Service 共用同一份。

### 2.3 生命周期

```
bindService(Intent, conn)
  → resolve 组件（显式组件优先；只有 action 时用类名启发式）
  → 取实例 → new Service() → Service.attach(context, ActivityThread, className, null, application, null)
  → onCreate() → onBind(intent) → 拿 IBinder
  → 主线程回调 conn.onServiceConnected(component, binder)
连接计数归零 → onUnbind() → onDestroy() → 实例出表

startService(Intent)
  → 同上创建 → onStartCommand(intent, 0, startId) → 保持存活
stopService(Intent)
  → started=false；无连接则 onUnbind/onDestroy
```

`Service.attach` 是隐藏 API，沿用与 `Activity.attach` 相同的反射策略（找参数最多的那个 `attach`）。

### 2.4 解析目标组件（当前局限与规划）

| 情况 | 现在 | 说明 |
|---|---|---|
| `intent.setComponent(pkg, cls)` | ✅ 直接命中 | GMS/SDK 最常见写法 |
| `intent.setPackage(pkg) + setAction(a)` | ⚠️ 启发式 | 用 action 末段比 Service 类名（`…droidguard.service.START` → `…DroidGuardService`），失败且 APK 只有 1 个 Service 才用它，全程记日志 |
| `Activity.bindService` | ❌ 未接管 | 那条路径走 AMS（`IServiceConnection`），需要完整的 AM 代理改造 |

**下一步（已写进 TODO）**：安装期把「action → service」索引写进 `apps.json`，
就能彻底摆脱启发式（GBox 其实是在安装期预注册组件桩的）。

---

### 2.5 ContentProvider 初始化（顺带补上）

真实 Android 的顺序是 `attachBaseContext → ContentProvider.onCreate → Application.onCreate`。
容器没有 AMS，所以系统永远不会替 guest 建 Provider → **依赖 `Provider.onCreate` 初始化的 SDK
（androidx Startup、Firebase、各类启动库）在容器里等于没初始化**。

`GuestProviderHost` 在 Application.onCreate **之前**扫描 APK 声明的 Provider，逐个
`instantiate → attachInfo → onCreate`，顺序与真实系统一致。

边界：只做**同进程初始化**；跨进程 `ContentResolver.query()` 需要 ContentResolver Hook，未做。

---

## 3 通知转发

### 3.1 为什么不能直接放行

guest 在自己进程里调 `NotificationManager.notify()` 时：

- 系统看到的调用方是**容器进程**（uid/pid 都是宿主的）；
- 通知里声明的包名是 guest 包名、图标资源也属于 guest 包；
- 结果：要么被 `SecurityException` 拒绝，要么图标加载失败崩溃。

所以必须由容器"翻译"一次：读 guest 的 `Notification`，用**宿主自己的**渠道重发。

### 3.2 实现：`BinderTap` 拦 `INotificationManager`

| 步骤 | 细节 |
|---|---|
| 接管 | `ServiceManager.sCache["notification"]` 换成 `BinderTap`（与账号注入同一套设施） |
| code | 运行期从 `android.app.INotificationManager$Stub.TRANSACTION_*` 读（`enqueueNotificationWithTag` / `cancelNotificationWithTag`），不写死 |
| 解析 | `NotificationRequest`：描述符 → pkg → opPkg → tag（可空）→ id → **Notification 起点** → userId |
| 读对象 | `data.setDataPosition(offset)` 后 `Notification.CREATOR.createFromParcel(data)` |
| 重发 | 提炼 `EXTRA_TITLE/EXTRA_TEXT/EXTRA_BIG_TEXT` → 宿主 `NotificationManager.notify(pkg, id, ...)`，渠道 `opengbox_container` |
| 点击 | `PendingIntent` → `ProxyActivity`（带 guest 包名），点通知直接回容器页 |
| 取消 | `cancelNotificationWithTag` → 宿主 `cancel(pkg, id)` |
| 其它 | 一律原样透传（创建渠道、查询开关等） |

**必须承认的信息损失**：RemoteViews（自定义布局）、大图、进度条、内联回复、媒体控件
在重发时会被丢弃，只保留标题 + 正文。要完整保留需要把 guest 的 RemoteViews 反序列化并
重绑到宿主资源，属于后续增强（工作量大，收益集中在音乐/下载类通知）。

---

## 4 推送网关（`:pushservice` 的等价物）

### 4.1 GBox 怎么做的

GBox 在主进程/`:pushservice` 里初始化华为 HMS + AGC（`agconnect-services.json`），
用**自己的 AGC 应用身份**接 Push Kit，再把消息分发给容器内的应用。
它内置的 microG 还编进了 `com.huawei.hms`（2,832 类），说明华为链路在它那里是一等公民。

### 4.2 我们怎么做的（如实说明边界）

```kotlin
interface PushTransport { fun start(onMessage: (PushMessage) -> Unit): Boolean; fun stop() }
├── HmsTransport      华为 Push Kit（需要 HMS Core + AGC 凭据 + SDK，见下）
└── LoopbackTransport 本地回环，用于验证"消息 → 通知"链路
```

`HmsAvailability` 只判定"**能不能接**"，不假装能推：

| 条件 | 缺失时的提示 |
|---|---|
| 设备有 HMS Core（`com.huawei.hwid`，兼容旧包名 `com.huawei.hms`） | "未检测到 HMS Core" |
| APK 带 `assets/agconnect-services.json` | "缺少 AGC 配置：把 AppGallery Connect 的 agconnect-services.json 放进 assets/" |

两条都满足时，`HmsTransport` 也需要集成方注入 `Delegate` 才启动，否则状态是
"已具备条件，但未接入 Push Kit SDK"。

**为什么不内置 SDK**：`com.huawei.hms:push` 与 AGC 凭据都属于"开发者自己的应用身份"，
开源工程分发一个公共 appId 既不合规也跑不通（推送是按 appId 投递的）。
所以本轮交付的是**完整可用的框架 + 明确的接入点**，而不是一个假装能收推送的空壳。

### 4.3 真跑起来需要什么（三条，缺一不可）

1. 在 AppGallery Connect 建应用，拿到 `agconnect-services.json` → 放 `app/src/main/assets/`；
2. 引入 `com.huawei.hms:push`（Huawei Maven 仓库）；
3. 服务端按 appId 向设备下发消息（或使用 AGC 控制台测试推送）。

设备侧还需：HMS Core 已安装（华为/鸿蒙设备默认有）、通知权限已授予。

---

## 5 真机验收清单

| # | 动作 | 期望 |
|---|---|---|
| 1 | 启动含 Service 的应用（含 microG） | 日志 `service 已创建：<pkg>/<cls> binder=true` |
| 2 | 同上 | `service bind: <pkg>/<cls>`，且应用不再报"无法连接 Google 服务" |
| 3 | 关闭应用后再启动 | `service 停止：…`（连接计数归零） |
| 4 | 让 guest 发一条通知 | 宿主通知栏出现"容器通知"，标题/正文正确；日志 `notify → 宿主通知栏` |
| 5 | 点该通知 | 打开对应 guest 的容器页 |
| 6 | guest 取消通知 | 宿主通知消失（`cancel：pkg=… id=…`） |
| 7 | 设置页 | "通知转发：已接管 2 个通知方法"；"推送通道（华为）"显示判定结果 |

日志：

```powershell
adb logcat -s OpenGBoxTrace | Select-String "service|notify|push"
```

---

## 6 已知限制

1. **`Activity.bindService` 未接管**：只支持 `Context.bindService` 路径（多数 SDK 走这条）。
2. **Service 仍在本进程**：`android:process` 不生效，跨进程崩溃隔离没有（GBox 用 `:vlappXX` 解决）。
3. **通知信息损失**：RemoteViews/大图/进度条/内联回复不保留（见 §3.2）。
4. **推送未接 SDK**：只到"判定 + 扩展点"，见 §4.3 的三条前置。
5. **Provider 未容器化**：依赖 `ContentProvider` 初始化的 SDK（Firebase、启动库）仍会在宿主里找不到 provider。
6. **角标/快捷方式/悬浮窗**未做。

---

## 7 与 GBox 的功能差距（更新）

| 功能 | GBox | 现在 |
|---|---|---|
| Activity 代理 | ✅ | ✅（单页 + 多页跳转） |
| Service 代理 | ✅ | ✅ 本轮（bind/start/stop，单进程） |
| ContentProvider | ✅ | 🟡 本轮（同进程初始化；跨进程 query 未做） |
| 多进程 `:vlappXX` | ✅ | ❌ |
| 通知统一管理 | ✅ | ✅ 本轮（标题/正文级） |
| 角标/快捷方式/悬浮窗 | ✅ | ❌ |
| 推送（华为通道） | ✅ `:pushservice` | 🟡 框架 + 判定（需 AGC/SDK） |
| 系统服务 Hook | 97 个 | 3 个（AM/account/notification） |
| 商店与下载管线 | ✅ | ❌ |
| 多开/多用户 | ✅ 100 槽位 | ❌ |

---

## 8 代码地图

| 文件 | 职责 |
|---|---|
| `runtime/GuestAppInstance.kt` | 每包一份实例（loader/resources/application/PM/完整性） |
| `runtime/GuestServiceHost.kt` | Service 生命周期与连接计数 |
| `runtime/NotificationBridge.kt` | `INotificationManager` 接管 + 通知重发 |
| `runtime/GuestContext.kt` | `bindService/startService/stopService` 路由 |
| `hook/BinderTap.kt` | 通用服务 tap（透传 + 定点接管） |
| `push/PushGateway.kt` | 推送扩展点、华为可用性判定、回环 transport |
| `app/ui/settings/SettingsScreen.kt` | 通知/推送状态展示 |

---

## 9 小结

本轮把"组件模型"从"只有 Activity"推到"Activity + Service"，
并补上通知与推送两条链路：

- **Service**：microG 这类"服务型"组件第一次真正可达；
- **通知**：容器内的通知能出现在宿主通知栏，点开回到容器页；
- **推送**：框架与判定就位，缺的是开发者自己的 AGC 凭据与 SDK —— 这一点没有含糊空间。

剩下的硬骨头是 **ContentProvider + 多进程**：它们决定"启动库类 SDK"与"崩溃隔离"，
也是 GBox 与当前实现差距最大的两块。
