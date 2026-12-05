# 第四十一部分 数据面与 Compose 宿主（R15）

> 时间：2026-12-06
> R14 拆掉了两道硬闸（Service 连接回调、GMS 合规）。R15 发现拆完之后**暴露出更深的
> 一层**：Play Store 的数据面根本不是 HTTP，而首页的 Compose 宿主也不读我们注入的
> ViewTree owner。本轮把这两条都用对照实验钉死，并修掉一个真实 bug。

---

## 1 已修：Service 按 action 解析（真实 bug）

### 症状

```
provider 跳过 org.microg.gms.phenotype.ConfigurationProvider：onCreate 返回 false
E Finsky: Phenotype.API is not available on this device
crossproc: 无法解析目标（caller=com.android.vending action=com.google.android.gms.phenotype.service.START）
```

### 根因

`GuestServiceHost.resolve()` 从 action 猜 Service 类名：

```kotlin
val wanted = action.substringAfterLast('.').lowercase()   // "START"
    .removeSuffix("start").removeSuffix("bind")            // ""   ← 空串
```

Play Store / microG 的 action 全部是 `<pkg>.service.START` 这种形状，
取了最后一段再剥后缀必定是空串，`wanted.isNotEmpty()` 永远 false，
**任何按 action 的 bind 都解析不到 Service**。

### 解法

读 APK 清单里 Service 的 `intent-filter`，按 action 精确匹配：

```
PackageItemInfo.intentFilter   （@hide，反射字段）
ServiceInfo.intentFilters      （@hide，反射字段）
IntentFilter.actionsIterator() （@hide，反射方法）
```

类名启发式只留作兜底（且空串时改用"父级段"而不是直接放弃）。

### 验证

`Phenotype.API is not available` 失败次数：**每轮多次 → 0 次**（`MobStoreFlagStore` 的
`Unable to update local snapshot` 也随之消失）。提交 `718c6b3`。

---

## 2 已钉死：FDL 数据面两种做法都不通

拆掉合规闸之后，gRPC 立刻报：

```
io.grpc.StatusRuntimeException: UNIMPLEMENTED:
  Method not found: com.google.android.finsky.ipc.downloadservice.DownloadService/GetDownloads
```

Play Store 的数据面走 **FDL = grpc over binder**：客户端 bind 自己的
`BackgroundProcessEndpointService` 拿一个 binder，之后所有 fdfe 请求走这个 binder，
而不是 Cronet/HTTP。

逆向 `BackgroundProcessEndpointService`（classes4.dex）：

```
class BackgroundProcessEndpointService extends Latju; {
    public Latjk; a;
    public bawm; b;

    public final IBinder onBind(Intent i) {
        super.onBind(i);
        return a.a();                       // ← gRPC server 的 binder
    }

    public final void onCreate() {
        super.onCreate();
        a.b(bdii.u().r(), b);               // ← 注册 gRPC 服务实现
    }
}
```

`onCreate` 里那一步 `a.b(..., b)` 才是"把 DownloadService 等方法注册进 gRPC server"。
我们的 `GuestServiceHost` 是反射 `newInstance()` + 反射调 `onCreate`，
**`a` / `b` 这两个字段从来没被注入**（它们是 Dagger/工厂在真正的 `:background`
进程里装配的），所以 server 空着 → 所有方法 UNIMPLEMENTED。

### 对照实验（两种做法都试过）

| 做法 | 结果 |
|---|---|
| 保 bind（当前） | 端点连上，每个请求 `UNIMPLEMENTED: Method not found: .../DownloadService/GetDownloads` |
| 放 bind（`BYPASS_FDL_ENDPOINT=true`） | `UNIMPLEMENTED: bindService(Intent { act=grpc.io.action.BIND ... }) returned false`，**客户端不回退直连 Cronet** |

第二种尤其重要：它推翻了 R14 的假设（"bind 失败就会回退 HTTP"）。
01:45 那轮确实有 `fdfe/streamNode` 成功，但那不是回退，而是那次 `RuntimeException
from bindService` 发生在**不同的时机**（代理返回 Boolean 导致 gRPC 建连中途崩，
客户端还没把 FDL 设为唯一数据面）。

结论：**必须让 `:background` 进程的 Service 真的被装配起来**，而不是绕过它。
这是容器进程虚拟化的缺口 —— Play Store 的 `:background` / `:cubes` /
`:instant_launcher` 等子进程目前全被塞进同一个 slot 进程。

---

## 3 已钉死：Compose 宿主是 R8 混淆的自研 View，不是 ComposeView

### 视图树（每帧都一样）

```
ContentFrame[1080x1848]
  ComposeView[0x0]          ← androidx 的标准壳，尺寸 0
    fij[0x0]                ← 真正的 Compose 宿主
PhoneskyProgressBar[144x144]  ← 一直转圈
```

### `fij` 是什么（classes.dex 反编译）

```
Class descriptor : 'Lfij;'
Access flags     : PUBLIC FINAL
Superclass       : 'Landroid/view/ViewGroup;'
Interfaces       : fft, eva, hig
```

它的 `onAttachedToWindow` 里做了**真机上的 Compose 挂载**：

```
invoke-static {v4}, Lgqc;.H:(Landroid/view/View;)Lhiu;      // 取 ViewTreeLifecycleOwner（自家版）
invoke-static {v4}, Libp;.r:(Landroid/view/View;)Ligq;      // 取 SavedStateRegistryOwner
...
if (v0 == null) throw new IllegalStateException(
    "Composed into the View which doesn't propagate ViewTreeLifecycleOwner!");
if (v1 == null) throw new IllegalStateException(
    "Composed into the View which doesn't propagateViewTreeSavedStateRegistryOwner!");
```

也就是说：Play Store **完全不读 androidx 的 `ViewTreeLifecycleOwner`**，
它用自家的 `Lgqc;.H(View)` / `Libp;.r(View)` 两个静态方法去取，
取到 null 就抛异常。

### 为什么我们的注入没用

我们注入的是 androidx 标准的 `ViewTreeLifecycleOwner.set(decor, owner)`。
dex 里 `androidx/lifecycle/` 只出现 **1 次**（就一个 `OnLifecycleEvent` 注解），
`Landroidx/lifecycle/LifecycleOwner;` 这个描述符**根本不存在**。
所以注入对它是死代码。

而且**没有任何异常打出来** —— 说明 `fij.onAttachedToWindow` 根本没被调用
（它连 0x0 都没测量过，说明它没走正常的 attach → measure 流程）。

### 下一步

1. 反编译 `Lgqc;.H(View)` 与 `Libp;.r(View)`，看它们读的是哪个字段/tag；
   然后按那个位置注入，而不是按 androidx 的位置。
2. 或者更省事：让 `fij` 真的走一遍 `onAttachedToWindow`。它现在是 0x0，
   说明父级 `ComposeView` 也没 attach —— canvas 桥模式下 guest decor 被塞进
   `GuestRenderView` 里手工 measure/layout，**不触发 attach**，所以整条
   `onAttachedToWindow → 取 owner → 抛异常或组合` 的链子从来没启动。

---

## 4 网络面的实测数据

不要被"没有网络"误导 —— 网络是通的，只是 Play Store 选择走 binder 而非 HTTP：

| 证据 | 数据 |
|---|---|
| app uid 流量 | 启动 20 秒内 `rx 41079409 → 41079409`、`tx 1736322 → 1746045`（有真实增量） |
| 活动连接 | `0F02000A:8DCA -> 079CFB8E:01BB st=01`（TCP 已建立，443） |
| 日志上传 | `PlayCommon: Successfully uploaded logs.` |
| Cronet | `Cronet version: 122.0.6238.3`，`Use Cronet HttpStack (QUIC: true, HTTP2: true)` |

只是 `fdfe/*` 的**业务请求**全部改走 FDL binder 了。

---

## 5 本轮提交

```
718c6b3 fix(service): 按 APK 清单的 intent-filter 解析 Service（不再靠类名猜）
30f8287 diag(compose): 按类型探测 Composition/Recomposer 字段 + FDL 端点开关
```

---

## 6 下一轮的可执行清单

1. **逆向 `Lgqc;.H(View)`**：定位 Play Store 自家 owner 的存放位置（字段名 / view tag /
   静态 map），改注入点。
2. **让 guest decor 真的 attach**：canvas 桥模式下手动 measure/layout 不触发
   `onAttachedToWindow`，`fij` 因此永远 0x0。真实窗口模式下 attach 了，但
   ComposeView 还是 0x0 —— 那说明卡在 owner 取不到（见 1）。
3. **`:background` 进程虚拟化**：给 Play Store 的子进程（`:background` / `:cubes` /
   `:instant_launcher`）各分配独立 slot，让 `onCreate` 里的依赖装配走真正的
   Application 初始化路径，而不是反射 new 一个字段全 null 的空壳。
