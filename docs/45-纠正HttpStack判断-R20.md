# 第四十五部分 纠正 HttpStack 判断 + 短名类名的真相（R20）

> 时间：2026-12-06
> 本轮推翻了自己上一轮的两个结论，也拿到了一个关键的实现知识。
> **结论先行：Play Store 一直在用 Cronet，从来没走 FDL。**
> 之前"必须让 FDL 通"的整条推理是错的。

---

## 1 关键纠正：`bcyw` 是 `bcyr` 的子类

R19 我根据 `mtp.a()` 的控制流判断：

```
mtp.c() == false → new Lbcyr   （Cronet 栈）
mtp.c() == true  → new Lbcyw   （FDL 栈）      ← 这个判断是错的
```

本轮核对类层次（classes5.dex）：

```
Class descriptor : 'Lbcyw;'
  Superclass     : 'Lbcyr;'      ← bcyw **继承** bcyr
```

`bcyw` 不是 FDL 栈，它是 **Cronet 栈的一个"带网络优化配置"的子类**
（多配 QUIC 提示、idle timeout、连接迁移等，见 `mtp.a()` 里往 JSONObject 塞的那些键：
`idle_connection_timeout_seconds`、`migrate_sessions_on_network_change_v2`、
`connection_options=TLPR`、`phonesky_cronet_cache`）。

而 `Use Cronet HttpStack (QUIC: %b, HTTP2: %b)` 这条日志的打印位置（dex 偏移 `0x0203`）
正好在**从 `0x0051`（bcyw 分支）一路走到方法末尾**的路径上 —— 也就是说：

> **这条日志出现 = 用的是 `bcyw`（Cronet 子类），不是 FDL。**

实测我们每轮都能看到这条日志：

```
D Finsky: [45] mtp.a(533): Use Cronet HttpStack (QUIC: true, HTTP2: true)
```

**Play Store 的 HTTP 数据面一直是 Cronet，从来没有走过 FDL。**

### 那 FDL 是什么

`BackgroundProcessEndpointService`（`grpc.io.action.BIND`）是**另一条独立通道**，
只服务于 `DownloadService/GetDownloads` 这类下载服务（R14 第一次看到的就是
`UNIMPLEMENTED: Method not found: .../downloadservice.DownloadService/GetDownloads`）。
它不通只影响"已安装/下载"模块，**不影响首页数据**。

所以 R14–R19 沿着的"FDL 是唯一数据面 → 必须让它通或让它降级"整条推理，
**前提就是错的**。

---

## 2 短名类名的真相（R19 报 CNFE 的原因）

R19 反射 `loadClass("Lmqo")` 报 `ClassNotFoundException`，我当时以为是
"R8 短名在运行期不可见"。本轮用同一个 `DexClassLoader` 做了一次批量探测：

```
短名探测（com.google.android.finsky.application.classic.ClassicApplication）
  Lmqo=X  mqo=OK  Lmqk=X  Lmqm=X  Lmtp=X  mtp=OK  Lapya=X  apya=OK
  com.google.android.finsky.application.classic.ClassicApplication=OK
```

**真相很简单：Java 类名不带你 dexdump 里那层 `L...;` 包装。**
`Lmqo;` 是 dex 类型描述符（type descriptor），运行期 `Class.getName()` 是 `mqo`。
R19 那轮的 `ClassNotFoundException` 纯粹是我写错了类名字面量。

> 这条记下来：**dexdump 的 `Class descriptor : 'Lfoo;'` → 运行期类名是 `foo`**。
> 以后所有按类名反射的地方都要去掉首尾的 `L` 和 `;`。

顺带确认：Play Store 的标志持有类（`mqo`，持有几十个 `Lapya` 静态字段）
在运行时**是可以正常加载并反射**的。

---

## 3 `finsky.enable_cronet` 这个开关动不了（有原因）

修正类名后用 `mqo.G` + `apya.override(Boolean.FALSE)` 去改，结果：

```
Cronet 强制开关：finsky.enable_cronet null → null
```

每次 `a()` 都返回 null。反编译 `apxr.a()`：

```
sget-object  Lapya;.c:Lapxx;          ← 全局配置源
iget-object  v1, Lapxr;.a:Ljava/lang/String;   // key
iget-object  v2, Lapxr;.b:Ljava/lang/Boolean;  // default
invoke-interface {v0, v1, v2}, Lapxx;.a:(String, Boolean) -> Boolean
```

**`a()` 不是"读当前值"，而是"向配置源查询"。** 而 `override(v)` 走的是：

```
sget-object Lapya;.c:Lapxx;
check-cast   Lapxy;
iget-object Lapya;.d:Ljava/lang/String;
invoke-virtual {v0, v1, v3}, Lapxy;.g:(String, Object)
```

写入的是同一个全局配置源 `Lapya.c`。在 `Application.onCreate` 之前那个配置源
还没建立（所以 `a()` 返回 null），但 `override` 写进去**不会抛异常**——
只是随后配置源被 Play Store 的初始化流程重建，写进去的值被冲掉了。

### 结论

这个开关**不该在 Application.onCreate 之前改**，应该在配置源就绪之后
（例如第一次 `mtp.a()` 之前，或 `onCreate` 完成后延迟一下）再改。
而且——按 §1 的结论，**改它也没有意义了**：现在已经是用 Cronet。

---

## 4 Cronet 从未被真正调用（决定性证据）

把 `cr_UrlRequest` / `cr_CronetEngineBuilderImpl` / `cr_CronetUrlRequestContext` /
`cr_UrlRequestBuilderImpl` 全部开到 VERBOSE 后跑一次，Play Store 进程（p21774）
只有两条 `cr_` 日志：

```
D cr_HttpFlagsLoader: Not loading HTTP flags because they are disabled in the manifest
I cr_CronetLibraryLoader: Cronet version: 122.0.6238.3, arch: aarch64
```

**没有一条 `cr_UrlRequest*` / `cr_CronetUrlRequestContext`。**
（同一时刻 Chrome 进程 18356 有 7 条 `cr_*`，说明 tag 机制本身是生效的。）

也就是说：Cronet 的 **so 加载了、引擎类初始化了，但一次请求都没建过**。

### 同时确认它确实准备好了发请求

同一轮里 Play Store 的时序（p21774）：

```
06:20:52.034  mtp.a(533): Use Cronet HttpStack (QUIC: true, HTTP2: true)   ← 选中 Cronet 栈
06:20:52.090  ukx.t(14):  Starting libraries load for -1659058599
06:20:52.092  ukx.t(284): Loaded library for account: [eDhgdgKPo4hZn60nWgUQTdDz-...]
06:20:52.097  key.d(165): Created new context: [DfeApiContext headers={User-Agent: Android-Finsky/41.3.28 ...}]
```

`DfeApiContext` 建出来了（这是 DFE 请求的上下文，含完整 UA），
库也按账号加载完了 —— 然后**静默**，没有任何请求发出。

---

## 5 主问题换成了：「为什么一个业务请求都不发」

| 项 | 状态 | 证据 |
|---|---|---|
| 容器渲染 / 资源 / 布局 | **正常** | microG 前端 86 节点完整渲染（R19） |
| 账号 token | 正常 | `getAuthToken` 命中容器账号 |
| GMS 合规查询 | 正常 | `DeviceCompliance: getDeviceCompliance()`，失败计数 0 |
| Phenotype API | 正常 | 失败计数 0 |
| 身份校验 | 正常 | `is not related` 计数 0 |
| HTTP 栈 | **Cronet（bcyw）** | `Use Cronet HttpStack (QUIC: true, HTTP2: true)` |
| Cronet 引擎 | 已加载 | `cr_CronetLibraryLoader: 122.0.6238.3` |
| DFE 上下文 | 已创建 | `key.d(165): Created new context: [DfeApiContext ...]` |
| **HTTP 请求** | **0 条** | `cr_UrlRequest*` 计数 0、`HTTP response for request` 计数 0 |
| FDL 下载通道 | 不通（只影响下载模块） | `UNIMPLEMENTED: DownloadService/GetDownloads` |

不再是"数据面选错"，而是**请求在进入 Cronet 之前就被挡下了**。

### 下一轮要查的

1. `DfeApiContext` 创建之后，谁负责把请求递交给 `bcys.execute(...)`。
   找到第一个调用点，看它是否在等某个 Future / 条件。
2. `PhoneskyProgressBar` 一直可见 = 首页状态机停在 loading。
   查它是等「首页内容」还是等「某个 consent / setup 步骤」。
3. 重点怀疑：`ukx`（library loader）之后是否还有一步
   「等待 GMS 的某个回调」没返回 —— 我们有大量 GMS service 是被容器接管的，
   任何一个 `onServiceConnected` 之后没有后续 callback 都会让这条链卡住。

---

## 6 本轮代码改动

- `GuestAppInstance.forceCronetHttpStack`：类名从 `Lmqo` 修正为 `mqo`，
  并且如实记录"这个开关在当前时机无效"的结论（保留代码作为诊断入口）。
- 本文档（两条结论纠正 + 一条实现知识）。
