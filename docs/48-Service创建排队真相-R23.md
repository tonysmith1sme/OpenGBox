# 第四十八部分 Service 创建排队真相（R23）

> 时间：2026-12-06
> 本轮给 `ensureRunningOnMain` 加了排队追踪与分段计时，拿到了
> **"排队了但从不执行"** 的确切证据，并把它修到 **排队 1ms 就创建成功**。
> 也试过一条更激进的路子，撞上了 Lifecycle 的主线程约束，已回滚（原因记录在案）。

---

## 1 关键证据：排队了，但从未开始

在 `postAtFrontOfQueue` 之前和任务体第一行各打一条日志：

```
service 排队创建：GmsDeviceComplianceService   callerThread=GoogleApiHandler  mainThread=main
service 开始创建：GmsDeviceComplianceService   排队等待=255ms          ← 执行了

service 排队创建：BackgroundProcessEndpointService  callerThread=AsyncTask #2  mainThread=main
（30 秒后）service 主线程创建超时（30s），继续等待：...BackgroundProcessEndpointService
（90 秒后）service 创建彻底超时（90s）：...BackgroundProcessEndpointService
```

`mainThread=main` 说明确实投到了主线程队列。而同一时刻的 ANR trace：

```
"main" prio=5 tid=1 Native
  native: #00 __epoll_pwait
  native: #01 android::Looper::pollOnce
  native: #04 android.os.MessageQueue.next
  native: #05 android.os.Looper.loopOnce
```

**"主线程在 epoll 等消息" + "队列里有任务却不执行" 同时成立。**

只可能是：消息被移除了（容器页启动那一大段里有
`removeCallbacksAndMessages`；我们自己没写，但 Play Store 自己的代码会这么干）。

---

## 2 顺带修掉的一条：同包服务不该跨进程

排查中发现容器把 `com.android.vending` 的 Service 转发到了 `:g2`：

```
broker code=1 com.android.vending → com.google.android.gms (:g2)
agent(com.tony.opengbox:g2) code=1 target=com.google.android.gms/null
```

`:g2` 里没有 vending 的 Application 上下文，端点服务的依赖注入全部拿不到。

**已修**：`GuestContext.bindService`（3 参和 4 参两个重载）里**同包优先在本进程创建**，
建不出来才退回跨进程。

---

## 3 试过并回滚的路子（重要，避免重复踩）

想法：既然主线程队列不可靠，那就**先在调用线程直接创建**，失败再退回主线程。

结果：
- 好的一面：端点服务从"永远不执行"变成"排队 90s 后成功"；
- 坏的一面：microG 的 `GmsDeviceComplianceService.onCreate` 里有
  `Lifecycle.handleLifecycleEvent`，非主线程直接抛：

```
IllegalStateException: Method handleLifecycleEvent must be called on the main thread
```

而且异常发生在 `onCreate` **内部**、服务已经半初始化，`runCatching` 捕获后
回退重建也救不回来（实例状态已脏）。同一批 Service 里 7 个有这个问题。

**结论：Service 一律主线程创建**这条不能动。已回滚，并在代码里写明原因。

回滚后干净重跑（清空 `engine.log`）：

```
超时：1 次（只有 WearableService，不影响首页）
Lifecycle 异常：1 次
端点服务：service 开始创建 排队等待=1ms → 已创建 binder=true
```

对比修复前：超时 28 次、端点服务永远超时。

---

## 4 端点服务现在能起来了

```
1796513213958  service 开始创建：BackgroundProcessEndpointService 排队等待=1ms
1796513214003  service 已创建：...BackgroundProcessEndpointService binder=true
1796513214003  service bind：...BackgroundProcessEndpointService binder=true
```

**排队 1ms、binder=true。** 这是 `InstallQueue/Init` 能通的前提条件。

不过请求数仍然是 0 —— 端点起来了，但 gRPC 服务端方法依然没注册
（R15 的结论：`onCreate` 依赖 Dagger 注入，我们反射 `newInstance()` 出来的实例
字段全 null）。所以下一步是**让这些注入字段真的有值**，而不是继续折腾调度。

---

## 5 累计修复与效果

| 项 | R22 前 | 本轮后 |
|---|---|---|
| Service 创建超时 | 28 / 轮 | **1 / 轮** |
| 端点服务创建 | 永远超时 | **排队 1ms，binder=true** |
| `WRITE_SECURE_SETTINGS` | 2 / 轮 | 0 / 轮 |
| Lifecycle 主线程异常 | 1 / 轮 | 1 / 轮（未恶化） |
| HTTP 请求 | 0 | 0（端点通了但 gRPC 方法未注册） |

---

## 6 下一步

1. **端点的 Dagger 注入**：`BackgroundProcessEndpointService.onCreate` 里
   `a.b(bdii.u().r(), b)` 用的注入字段，反射 newInstance 之后全是 null。
   应该在创建前后主动填充 —— 找 Play Store 自己的 Application 里
   那个 component 对象，用它的 provide 方法拿到实例。
2. 或者：让端点服务的 `onBind` 直接返回一个**我们自己实现的 gRPC ServerBinder**，
   把 `InstallQueue/Init` 等少数几个方法手工应答（Init 大概率只要回个空成功）。

---

## 7 本轮代码改动

- `GuestServiceHost.ensureRunning`：排队 / 开始创建日志（带 callerThread、排队时长）
- `GuestServiceHost.ensureRunningOnMain`：分段计时（只报 ≥200ms 的步骤）
- `GuestServiceHost.ensureRunning`：`postAtFrontOfQueue` + 30s/90s 两段等待
- `GuestContext.bindService`（两个重载）：**同包优先在本进程创建**
- `GuestServiceHost`：`lifecycleAffinity` 字段 + `stopInstance` 里对非主线程创建的
  Service 把 `onDestroy` 排到主线程（当前已回滚直接创建，此机制保留备用）
- 新增 [docs/48-Service创建排队真相-R23.md](docs/48-Service创建排队真相-R23.md)
