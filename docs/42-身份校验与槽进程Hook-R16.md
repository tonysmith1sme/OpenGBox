# 第四十二部分 身份校验与槽进程 Hook（R16）

> 时间：2026-12-06
> R16 的主题是**身份**：Play Store 的数据面之所以不通，不是网络问题，也不是服务
> 找不到，而是 microG 在槽进程里做 UID / 包名一致性校验时看得见宿主。本轮把这条链
> 上的三个错误全部打到 0，并修掉两个"读不到清单"的实现缺陷。

---

## 1 关键结论：错误计数确实归零

同一次启动、logcat 全量去重后的统计：

| 错误 | R15 | R16 |
|---|---|---|
| `SecurityException: UID [...] is not related to packageName [...]` | 3 次/启动 | **0** |
| `Phenotype.API is not available on this device` | 3 次/启动 | **0** |
| `crossproc: 无法解析目标（action=...phenotype.service.START）` | 每轮必现 | **0** |

并且 `org.microg.gms.phenotype.PhenotypeService` 第一次真的被创建、并完成握手：

```
D PhenotypeService: onBind: Intent { act=com.google.android.gms.phenotype.service.START ... }
D PhenotypeService: bound by: GetServiceRequest[PHENOTYPE, packageName="com.android.vending", ...]
```

在此之前它一直是 `org.microg.gms.DummyService`（空实现）。

---

## 2 根因一：槽进程根本没装框架 Hook

### 现象

`AmHook` 明明实现了 `getRunningAppProcesses` 的改写，日志里也有一条改判记录，
但 microG 那边照样抛 UID/包名不一致：

```
hook: AMS.getRunningAppProcesses 改判为本进程（com.android.vending.mgc，pid=12379）   ← 界面进程，装了 Hook
E GoogleApiManager: SecurityException: UID [10051] is not related to packageName
    [com.android.vending] (seems to be com.tony.opengbox)                            ← 槽进程 p12495，没装
```

### 根因

`installFrameworkHooks()` 只在 `ProxyActivity`（承载界面的进程）里调用。
而 guest 的 **Service 跑在 `:gN` 槽进程**里（`SlotServiceBase.onBind` → `GuestServiceHost`），
那个进程里的 `IActivityManager` 是真实实现 —— guest 看到的就是宿主环境。

### 解法

`SlotServiceBase.onBind` 里也装一次（幂等）：

```kotlin
runCatching { engine.installFrameworkHooks() }
```

验证：槽进程日志出现 `framework hook installed=true target=ATMS+AMS note=ATMS:ok；AMS:ok`。

---

## 3 根因二：microG 的身份校验走 `getRunningAppProcesses`

### 逆向

`org.microg.gms.common.PackageUtils.getAndCheckPackage(ctx, pkg, uid, extra)`
（classes.dex，`dexdump` 行 746758 附近）第一步：

```
invoke-static {v2, v5}, PackageUtils.packageFromProcessId:(Context;I)String
if-nez v5 → 走 getPackagesForUid(uid) 那条备选路
```

而 `packageFromProcessId` 是：

```
ActivityManager am = ctx.getSystemService("activity")
List<RunningAppProcessInfo> list = am.getRunningAppProcesses()
遍历找 pid 匹配 → 返回 info.pkgList[0]
```

容器里 `pkgList[0]` 是 `com.tony.opengbox`，于是：

```
SecurityException: UID [10051] is not related to packageName [com.android.vending]
  (seems to be com.tony.opengbox)
```

后果是 Play Store 调**任何** GMS 服务都失败（`GoogleApiManager: Failed to get service from broker`），
全部退化成 "API is not available on this device"。

### 解法

`AmHook` 直接伪造 `getRunningAppProcesses()` 的返回值：**只回本进程一条**，
`processName` / `pkgList` 改写成当前 guest 包。

挑包名不能随便拿注册表第一个 —— 实测会拿到 `com.android.vending.mgc`（GBox 的商店壳）。
现在按**调用栈**判断当前是谁在问（栈里出现哪个容器包的类路径特征），再退回列表第一个。

---

## 4 根因三：`getPackageArchiveInfo` 不含 intent-filter

### 现象

R15 加了"按清单 intent-filter 解析 Service"，但日志说明它从来没命中：

```
按 action 改判失败：com.google.android.gms.phenotype.service.START 不在清单里
  （已知 action 0 条，例：[]）
```

### 根因

`PackageManager.getPackageArchiveInfo(apk, GET_SERVICES)` **不解析 `<intent-filter>`**。
回来的 `ServiceInfo` 里 `intentFilter` / `intentFilters` 全是 null，
反射读 `PackageItemInfo.intentFilter` 自然一条都拿不到。

### 解法

自己解析 APK 里的 `AndroidManifest.xml`（二进制 AXML）：

1. `ZipFile(apkPath).getEntry("AndroidManifest.xml")` 读原始字节；
2. 解 `StringPool` chunk（type `0x0001`，支持 UTF-8 / UTF-16 两种长度编码）；
3. 按 `START_TAG`（`0x0102`）/ `END_TAG`（`0x0103`）遍历，
   维护"当前 `<service name=...>`"，遇到 `<action name=...>` 就记一条映射。

实测解析出 **224 条** action → Service 映射：

```
清单 intent-filter（AXML 解析）：224 条
```

配合"DummyService 作为显式组件时按 action 改判"，`PhenotypeService` 终于被选对。

---

## 5 顺带修：Provider `onCreate` 返回 false 不再丢弃

microG 的 `org.microg.gms.phenotype.ConfigurationProvider.onCreate()` 源码就是：

```java
Log.d("GmsPhenotypeCfgProvider", "unimplemented Method: onCreate");
return false;
```

但它的 `query()` **是实现了的**（返回 key/value 两列的 `MatrixCursor`）。
系统对 `onCreate` 返回 false 的处理是"把这个 provider 丢掉"，
于是 Play Store 走 "Phenotype.API is not available" 分支，首页布局依赖的实验 flag 全拿不到。

改成"记一条日志、仍然保留实例"。容器内可应答 provider 数量 **8 → 14**。

---

## 6 仍卡住的点

视图树依然是：

```
ContentFrame[1080x1920] | ComposeView[0x0] | fij[0x0] | PhoneskyProgressBar[0x0]
```

`compose={无 Composition/Recomposer 字段（混淆）}` —— R8 把 `fij` 的字段全改了名，
按类型名也扫不到 `Composition` / `Recomposer`，说明**组合对象确实还没创建**。

数据面仍然卡在：

```
io.grpc.StatusRuntimeException: UNIMPLEMENTED:
  Method not found: com.google.android.finsky.ipc.downloadservice.DownloadService/GetDownloads
```

即 §2 里 FDL 端点的问题（R15 已钉死：保 bind / 放 bind 都不通，必须让 `:background`
进程的依赖装配真的跑起来）。

---

## 7 本轮提交

```
ad47d6a fix(identity): 槽进程也装框架 Hook + 伪造 getRunningAppProcesses
```

新增反编译辅助工具（都在 `tools/`，纯 Python，无第三方依赖）：

| 工具 | 用途 |
|---|---|
| `dex_slice.py` | 按类描述符切出 dexdump 片段（190MB 文本里定位类） |
| `dex_methods.py` | 列出类的全部方法名+签名，或打印命中方法的指令 |
| `dex_fields.py` | 列出类的字段名→类型映射 |
| `dex_body.py` | 打印某个方法的完整指令体 |
| `dex_owner.py` | 给定 dump 行号，反查它属于哪个类/方法 |
