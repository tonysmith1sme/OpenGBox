# 第四十七部分 InstallQueue/Init 卡死与主线程调度（R22）

> 时间：2026-12-06
> 本轮把「Play Store 不发请求」追到了**一个具体的挂起调用**，
> 并顺手修掉一个把主线程拖垮的性能 bug（超时数 28 → 2）。

---

## 1 决定性发现：`InstallQueue/Init` 永久 PENDING

翻 Play Store 进程里所有 `status=PENDING` 的 Future，找到这一条：

```
askz@b439f81[status=PENDING, setFuture=[
  asla@52a6826[status=PENDING, info=[
    inputFuture=[bbkz@22e1c67[status=PENDING, info=[
      bbkz{clientCall=tfv{delegate=bbal{
        method=baur{
          fullMethodName=com.google.android.finsky.ipc.installqueue.InstallQueue/Init,
          type=UNARY, idempotent=false, safe=false, ...
```

**Play Store 在等一个 gRPC UNARY 调用 `InstallQueue/Init` 返回，而它永远不返回。**

这条 gRPC 走的是 FDL（grpc over binder，`BackgroundProcessEndpointService`）——
也就是说 R20 得出"FDL 不参与数据面"这个结论**只对首页数据成立，
对初始化链是错的**：`InstallQueue/Init` 是初始化的一环，它挂在 FDL 上。

---

## 2 但让 FDL 起不来的是别的东西：Service 创建超时

把 R21 的 FDL 强制失败关掉、让端点服务按正常路径在容器内创建，日志是这样：

```
service 主线程创建超时：com.android.vending/...BackgroundProcessEndpointService
hook: AMS.bindServiceInstance 容器内绑定失败（无 binder）：...BackgroundProcessEndpointService
service 已创建：...BackgroundProcessEndpointService binder=true        ← 2ms 后才建好，但已经晚了
```

同一轮里 7 个服务全部超时：

```
com.android.vending/...BackgroundProcessEndpointService
com.google.android.gms/...clearcut.ClearcutLoggerService
com.google.android.gms/...DummyService
com.google.android.gms/...phenotype.PhenotypeService
com.google.android.gms/...safetynet.SafetyNetClientService
com.google.android.gms/...usagereporting.UsageReportingService
com.google.android.gms/...wearable.WearableService
```

所以因果链是：

```
Service 创建超时 → bindAndGet 返回 null → FDL 端点起不来
  → InstallQueue/Init 永久 PENDING → 初始化链卡住 → 不发任何请求
```

---

## 3 主线程其实是空闲的（ANR 栈证明）

`kill -3` 抓 ANR trace，主线程栈：

```
"main" prio=5 tid=1 Native
  native: #00 __epoll_pwait
  native: #01 android::Looper::pollOnce
  native: #02 android_os_MessageQueue_nativePollOnce
  native: #04 android.os.MessageQueue.next
  native: #05 android.os.Looper.loopOnce
  native: #11 android.os.Looper.loop
  native: #17 android.app.ActivityThread.main
```

**主线程停在 epoll 等消息，一点没堵。** 所以不是"主线程被 UI 占满"这种解释。

---

## 4 真凶：容错网 watchdog 每 150ms 做一次全线程栈采集

`GuestCrashGuard` 的 watchdog：

```kotlin
while (true) {
    ...
    val threads = Thread.getAllStackTraces().keys.toList()   // ← 极重
    threads.forEach { t -> if (t.uncaughtExceptionHandler !== handler) t.uncaughtExceptionHandler = handler }
    ...
    Thread.sleep(150)                                        // ← 150ms 一次
}
```

`Thread.getAllStackTraces()` 会 **suspend 所有线程**再逐个取栈。150ms 一次意味着
容器主线程几乎一直在被打断，`postAtFrontOfQueue` 投递的任务迟迟轮不到执行
（实测 90 秒都没跑到）。

### 本轮修复

1. watchdog 间隔 **150ms → 3000ms**；
2. `ensureRunning` 的等待逻辑改成
   - `postAtFrontOfQueue`（而不是普通 post）—— 模拟真机上 AMS 同步调度的优先权；
   - 30 秒后不放弃，再等 60 秒（原来 10 秒就直接返回 null，那对 `bindAndGet` 是硬失败）。

### 效果

```
Service 创建超时：28 次 → 2 次
```

只剩两个（`BackgroundProcessEndpointService` 和 `ClearcutLoggerService`），
其余 5 个都能正常创建了。

---

## 5 还差什么

端点服务仍然超时。既然主线程空闲、watchdog 也降频了，那说明
`ensureRunningOnMain` **里创建这个 Service 本身的某一步会阻塞**。

下一步该做的是给 `ensureRunningOnMain` 逐段加计时日志
（`GuestAppRuntime.get` / `loadClass` / `newInstance` / `attach` / `onCreate`），
看它卡在哪一步。特别是 `attach` —— 那是反射填 `Service.mBase` 之类的字段，
其中一步可能会走到 `Application.onCreate` 相关的锁。

---

## 6 本轮代码改动

- `GuestCrashGuard`：watchdog 间隔 150ms → 3000ms（附性能说明）
- `GuestServiceHost.ensureRunning`：`postAtFrontOfQueue` + 30s/90s 两段等待
- `AmHook.BYPASS_FDL_ENDPOINT` → `false`（让 FDL 端点按正常路径创建）
- `GuestContext` 移除 FDL 强制失败拦截
- 新增 `SettingsWriteGuard`（系统 Settings 写入接管，见 docs/46 的延伸）
- 新增 `ContainerSettingsProvider`
