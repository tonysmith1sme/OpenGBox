# 第二十一部分 跨进程 Service

> 时间：2026-12-04
> 目标：补上多进程之后留下的最后一个组件缺口 —— guest A（`:g3`）bind 属于 guest B（`:g5`）的服务。
> 这是 GBox `com.vlite.sdk.servicehook` 那套"Binder 包装/转发"的等价实现。

---

## 1 问题

多进程上线后，每个 guest 跑在自己的 `:gN` 里。于是出现一个新问题：

```
:g3 里的应用 A ── bindService(com.google.android.gms 的 service) ──▶ ?
```

- 目标是**另一个容器应用**（microG，槽位在 `:g5`）；
- 本进程里 new 一个 microG Service 是错的：那份状态与 `:g5` 里的是两套，数据永远不同步；
- 交给系统也不行：`com.google.android.gms` 不在系统 PackageManager 里。

所以必须"让目标进程把 Service 起起来，再把它的 Binder 交回来"。

---

## 2 为什么不能直接把 Binder 传过去

`Binder` 对象只在**创建它的进程**里有效。跨进程传递必须经过一次 Binder transaction：
写进 `reply` 的 IBinder 由 Binder 驱动在接收端生成代理。因此需要一个**中转方**：

```
:g3  (调用方)
 └─ bind ContainerBrokerService ────────────▶ 主进程：拿到 IBroker 代理
      └─ IBroker.bind(caller, target, class, intentUri)
           ├─ 按 target 的槽位算出 :g5
           ├─ bindService(SlotService5) ────▶ :g5 启动（进程被叫起来）
           │    └─ onBind 返回 ProcessAgent
           └─ IProcessAgent.bind(...) ───────▶ :g5 内 new 出 guest 的 Service
                ◀── 该 Service 的 IBinder
           ◀── 原样写回 reply（跨进程后成为指向 :g5 的代理）
 ◀── onServiceConnected(component, binder)
```

主进程是唯一"认识所有槽位"的地方，所以由它中转。这和 GBox 的 `servicehook` 分层一致：
容器内核有一层 Binder 中转，业务进程只看到普通的 Binder 代理。

---

## 3 实现

### 3.1 路由决策（纯函数，可单测）

```kotlin
ServiceRoute.decide(targetPackage, callerPackage, containerPackages)
  ├─ target 不在容器内            → SYSTEM        （交回系统）
  ├─ target == callerPackage      → SAME_PROCESS  （本进程起）
  └─ 其它容器内包                 → CROSS_PROCESS （走中转）
```

### 3.2 线协议（`CrossProcProtocol`）

不依赖隐藏 AIDL，自己定两个描述符：

| 描述符 | code | 参数 | 应答 |
|---|---|---|---|
| `opengbox.crossproc.IBroker` | 1 BIND | caller, target, class, intentUri | `int flag + binder` |
| 同上 | 2 UNBIND | 同上（intentUri 空） | void |
| 同上 | 3 START | 同上 | `int ok` |
| `opengbox.crossproc.IProcessAgent` | 1/2/3 | 同上 | 同上 |
| 两者 | 4 PING | — | `int 1` |

Intent 用 `Intent.toUri(URI_INTENT_SCHEME)` 序列化，丢了就用组件名重建。

### 3.3 进程侧（目标进程 `:g5`）

`SlotService5` 是 manifest 里声明了 `android:process=":g5"` 的常驻 Service，
`onBind` 返回 `ProcessAgent`。后者的 `CODE_BIND` 会调用
`GuestServiceHost.bindAndGet(intent, caller)`：解析组件 → 实例化 → `Service.attach` →
`onCreate` → `onBind` → 返回 IBinder，并把连接计数 +1（对应 `unbindComponent` 减一）。

### 3.4 主进程侧（中转）

`ContainerBrokerService.onBind` 返回 `CrossProcessBroker`：

1. `slotOf(target)` 查登记表 → `SlotProcesses.indexFor(slot)`；
2. `agentFor(index)`：缓存里没有就 `bindService(SlotServiceN)`（**这就是把进程叫起来的动作**），
   用 `SelfServiceConnector` 有界等待（5 秒）拿到 Agent；
3. 把请求转发给 Agent，回传 binder。

### 3.5 调用方侧（`:g3`）

`CrossProcClient.bind()` **立即返回 true**（符合 `bindService` 语义），后台线程里：

```
连接 Broker（首次）→ transact(BIND) → 主线程回调 conn.onServiceConnected(component, binder)
```

`unbind` / `startService` 同理；`GuestContext` 只在路由判定为 CROSS_PROCESS 时才走这条路径。

---

### 3.6 回调 binder 代理与死亡通知

跨进程 bind 之后有两个"细活"，本轮补齐：

**（1）回调 binder 代理（双向）**

线协议新增 `CODE_WATCH` / `CODE_UNWATCH` 与描述符 `opengbox.crossproc.IDeathNotifier`。
调用方在 WATCH 请求里**把自己的回调 binder 写进 parcel**：

```
:g3 的 DeathNotifierBinder ──(写进 WATCH 请求)──▶ 主进程（内核生成代理）──▶ 保存
                                                          目标进程死亡时反向 transact onDied
                                            ◀──────────────┘
:g3 的 onDied → ServiceConnection.onServiceDisconnected
```

这条链路本身就是"回调 binder 跨进程代理"的完整验证：binder 从 `:g3` 出发，
经主进程保存，最后由主进程发起反向调用落回 `:g3`。

**（2）死亡通知（两条路同时上）**

| 路径 | 机制 | 特点 |
|---|---|---|
| 本地 | 对拿到的 binder `linkToDeath` | 内核级，最快；不需要中转 |
| 远端 | 主进程对 Agent `linkToDeath` → 反向 transact notifier | 顺带丢掉中转站的死 Agent 缓存 |

去重：`Binding.notified` 标记，任一路径先到只回调一次。

主进程侧还要处理"缓存里的 Agent 已死"：

```
onAgentDied(processIndex):
  agents.remove(index)                 ← 下次 bind 会重新拉起进程（否则拿到死 binder）
  watchers.takeDead(index)             ← 取出该进程所有观察者
  → 逐个 notifyDied(notifier, pkg, cls)
```

`DeathWatchRegistry` 是纯逻辑：同一 `(进程, 目标, 类)` 只保留最后一个观察者
（避免重复通知），`takeDead` 一次性取走并清空。

---

## 4 真机验收清单

| # | 动作 | 期望日志 / 现象 |
|---|---|---|
| 1 | 启动 A（`:g3`），A 去 bind microG 的服务 | `crossproc: bind com.google.android.gms/…` |
| 2 | 同上 | 主进程 `broker: 已连接 :g5（SlotService5）` + `:g5` 进程被创建 |
| 3 | 同上 | `crossproc: 已提供给 com.example.a → com.google.android.gms/…`（`:g5` 侧日志） |
| 4 | A 的内页拿到 binder 后调用 | 调用真正落到 `:g5`：`adb shell ps` 里 `:g5` 的 pid 与 A 不同，且方法生效 |
| 5 | A 解绑 | `broker code=2`；`:g5` 侧 `service 停止：…`（无其它连接时） |
| 6 | microG 已在 `:g5` 起过，A 再次 bind | 直接复用（不再重复 `bindService(SlotService)`） |
| 7 | A 连上后杀掉 `:g5` 进程（`adb shell kill <pid>`） | A 收到 `onServiceDisconnected`；日志 `crossproc: onServiceDisconnected …` |
| 8 | 同上 | 主进程日志 `broker: :gN 已死亡，通知 N 个调用方`；再次 bind 会把进程重新拉起 |
| 9 | A 解绑 | `broker code=6`（UNWATCH）+ `code=2`（UNBIND）；登记表清空 |

```powershell
adb logcat -s OpenGBoxTrace | Select-String "crossproc|broker|agent|slot service"
adb shell ps -A | Select-String "com.tony.opengbox"
```

---

## 5 已知限制

1. **AIDL 方法参数里的 callback binder**：内核会自动代理（这条路本来就通），
   本轮补的是"经主进程保存、稍后反向调用"的那种（死亡通知即为此形态）。
2. **`startService` 的 `onStartCommand` 返回值不跨进程**（只回 bool）。
3. **进程常驻**：`SlotService` 是 `START_STICKY`，被拉起后会常驻到系统回收；
   当前没有"空闲超时回收"策略。
4. **每次跨进程 bind 有一次进程唤醒成本**（首次 100~500 ms，取决于 APK 大小与 native 解包）。
5. **死亡通知只覆盖 Service 所在进程整体死亡**；单个 Service 被 `stopService` 不会触发
   `onServiceDisconnected`（与真实 Android 一致）。
6. **仅 Context.bindService 路径**：`Activity.bindService` 仍走 AMS（与第二十部分一致）。

---

## 6 代码地图

| 文件 | 职责 |
|---|---|
| `runtime/crossproc/CrossProcProtocol.kt` | 线协议、`ServiceRoute`、`SelfServiceConnector`、`BinderCall` |
| `runtime/crossproc/ProcessAgent.kt` | 目标进程内的代理（起 Service、回传 binder） |
| `runtime/crossproc/SlotServices.kt` | 8 个槽位常驻 Service |
| `runtime/crossproc/ContainerBrokerService.kt` | 主进程中转站 |
| `runtime/crossproc/CrossProcClient.kt` | 调用方异步客户端 |
| `runtime/GuestContext.kt` | 按 `ServiceRoute` 分流 |
| `runtime/GuestServiceHost.kt` | `bindAndGet` / `unbindComponent` / `startAndForget` |
| `core/src/main/AndroidManifest.xml` | 8 个 `:gN` Service + 主进程 Broker Service |

---

## 7 与 GBox 的对照

| 维度 | GBox | 现在 |
|---|---|---|
| 中转层 | `servicehook`（Binder 包装/解包、MediaSession 代理等） | `ContainerBrokerService` + `ProcessAgent` |
| 进程唤醒 | 组件桩（1,200 个） | 8 个 `SlotServiceN` |
| 回调代理 | 有（`servicehook/utils`） | ✅ 本轮（WATCH/UNWATCH + notifier 反向调用） |
| 死亡通知 | 有 | ✅ 本轮（本地 linkToDeath + 远端 notifier，去重） |

---

## 8 小结

- 现在 `:g3` 能把 `:g5` 里的 Service 起起来并拿到**真正跨进程**的 Binder；
- **回调 binder 可双向代理**（调用方把 notifier 交给主进程保存，死亡时反向调用）；
- **死亡通知已通**：本地 `linkToDeath` + 远端 notifier 双路，去重后回调
  `onServiceDisconnected`，并顺带清掉中转站的死 Agent 缓存；
- 三个参与方（调用方 / 中转 / 目标）都只用公开的 `Parcel`/`IBinder` API，没有隐藏 AIDL 依赖。
