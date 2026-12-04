# 第二十七部分 容器引擎结构对齐 GBox（R1：组件桩与槽位进程）

> 时间：2026-12-04
> 目标：把容器引擎的**结构**做到与 GBox（`com.vlite.sdk`）一致，必要时反编译取证。
> 本轮（R1）完成：真实结构取证、组件桩族与槽位进程的 1:1 落地、索引编码对齐、路线图。

---

## 1 "一模一样"的判定标准

不是"功能差不多"，而是**逐项对齐可验证的结构要素**：

| 要素 | 判定方式 |
|---|---|
| 包结构 | `com.vlite.sdk` 的包清单在我们的引擎里有对应包 |
| 组件桩 | 族数量、每族槽位数、类名规则、基类行为一致 |
| 槽位进程 | 进程数与取模规则一致（`:vlapp01..64` ↔ `:g1..:g64`） |
| 索引编码 | `stubId = userId*100000 + idx` 可逆、语义一致 |
| manifest 声明 | activity/service/provider 的属性集（process/taskAffinity/configChanges/theme/orientation/PIP）一致 |
| 关键类职责 | 客户端 / 服务端 / 代理 / 服务 Hook 的分层职责一致 |

---

## 2 GBox 的真实结构（反编译取证）

证据来源：`.analysis/jadx/sources/com/vlite/sdk/**`（约 1000 个 Java 文件）与
`.analysis/apktool/AndroidManifest.xml`。

### 2.1 包清单（文件数）

| 包 | 文件数 | 职责 |
|---|---|---|
| `client` | 58 | 客户端：把组件请求发给服务端 |
| `server` | 169 | 服务端：`virtualservice`(145)、`customservice`(10)、`proxy`(3) |
| `proxy` | 28 | 组件桩与系统组件代理（`ComponentProxyStubs`、`StubService`、`ResolverActivity`…） |
| `p000` | 242 | 混淆的系统服务 Hook（`j1.java` 等） |
| `reflect` | 339 | 反射桥（隐藏 API 访问） |
| `context` | 39 | Context 伪造链 |
| `utils` | 36 | 工具 |
| `application` | 22 | Application/Instrumentation 代理 |
| `compat` | 16 | 版本兼容 |
| `model` | 14 | 模型 |
| `gms` | 12 | GMS 代理 |
| `servicehook` | 10 | Binder 包装/解包、MediaSession 代理 |
| `systemservice` | 5 | 系统服务枚举 |
| `logger`/`trace`/`jni`/`annotation`/`event`/`extension`/`ad`/`openid` | 3/3/3/4/5/3/1/1 | 辅助 |

### 2.2 组件桩（重点）

`com/vlite/sdk/proxy/ComponentProxyStubs.java`：

```java
public final class ComponentProxyStubs {
    public static final int a = 1;      // 族起始下标
    public static final int b = 100;    // 每族槽位数
    public static final class Activity01 extends com.vlite.sdk.proxy.i {}
    public static final class Activity0a extends com.vlite.sdk.proxy.i {}
    ...
}
```

- **12 族 × 100 槽 = 1200 个空壳类**；命名 `<族><两位十六进制槽号>`（`01..0f, 10..64`）；
- 12 族：`Activity`、`ActivityPortrait`、`ActivityLandscape`、`ActivityPIP`、
  `ActivityPIPPortrait`、`ActivityPIPLandscape`、`ActivityDialog`、`ActivityDialogLandscape`、
  `Service`、`ForegroundService`、`TelecomService`、`ContentProvider`；
- 基类 `i`：`abstract Activity`，`onCreate` 里 `super.onCreate` 后判断
  `com.vlite.sdk.compat.c.r()`（是否接管），**不接管就 `finishAndRemoveTask()`** ——
  也就是"桩只负责让系统真的启动一个 Activity，接管逻辑在客户端"。

### 2.3 manifest 声明

```xml
<activity android:name="com.vlite.sdk.proxy.ComponentProxyStubs$Activity01"
    android:exported="false"
    android:process=":vlapp01"
    android:taskAffinity="com.vlite.stub.ta"
    android:configChanges="mcc|mnc|locale|touchscreen|…|fontScale"
    android:theme="@style/DefTheme" />
```

- **800 个 activity 元素**（8 个 Activity 族 × 100），每条都带
  `android:process=":vlapp01..:vlapp64"`、统一的 `taskAffinity`、超长 `configChanges`；
- 族特有的属性：`portrait/landscape` 屏向、`supportsPictureInPicture`、
  `ActivityDialog*` 用 `Theme.Dialog`；
- 另有 Service 三族与 ContentProvider 族的声明，合计 1200 个组件；
- 进程名共 **103 个**（宿主相关 + `:pushservice` + `:vlapp01..:vlapp64`）。

---

## 3 本轮落地（R1）

### 3.1 新增 `engine/proxy` 包

```
core/src/main/java/com/tony/opengbox/core/engine/proxy/
├── ComponentProxyStubs.kt   ← 12 族 × 100 = 1200 个空壳类（生成）
├── StubComponents.kt        ← StubActivityBase / StubServiceBase / StubContentProvider / StubDispatch
└── StubRegistry.kt          ← stubId 编码、类名规则、槽位→进程
```

**`ComponentProxyStubs.kt`** 由 `tools/gen_gbox_stubs.py` 生成（**不要手改**）：

```kotlin
object ComponentProxyStubs {
    const val FAMILY_START = 1
    const val SLOT_COUNT = 100
    val FAMILIES: List<String> = listOf("Activity", …, "ContentProvider")
    class Activity01 : StubActivityBase()
    …
    class ContentProvider64 : StubContentProvider()
}
```

- 族名与顺序与 GBox 完全一致（顺序决定 `stubId` 语义，单测已锁死）；
- 槽号用两位十六进制（`0f`、`10`、`64`），与 GBox 一致。

**`StubComponents.kt`**：与 GBox 的 `i` / `StubService` / `StubContentProvider` 对应，
`StubActivityBase.onCreate` 的行为也一致 —— 不接管就 `finishAndRemoveTask()`。
接管点集中在 `StubDispatch`（对应 GBox 的 client/server 之间的接口），
本轮先留日志实现，接管逻辑随 R3 的 ActivityThread 托管改造接入。

**`StubRegistry.kt`**：对齐 GBox 的编码

```kotlin
stubId = userId * 100_000 + familyIndex * 100 + (slot - 1)
decode(stubId) = (userId, familyIndex, slot)
className(family, slot) = "…ComponentProxyStubs$<Family><hexSlot>"
processFor(slot) = ":g${((slot-1) % 64) + 1}"
```

（槽位 1 基、编码减一，保证 `stubId` 在 `[0, 100000)` 内连续且可逆，单测覆盖可逆性。）

### 3.2 进程数与槽位数对齐

| 项 | 之前 | 现在（= GBox） |
|---|---|---|
| 槽位进程 | 16（`:g1..:g16`） | **64**（`:g1..:g64`） |
| 容器槽位 | 16 | **100**（`AppRegistry.MAX_SLOTS`） |
| 组件桩 | 16 个入口页 | **1200**（12 族 × 100） |
| manifest 组件 | 32 | **1328 处 `android:process`**、864 个 activity 元素 |

槽位进程入口页（`Slot1..64Activity`）与槽位服务（`SlotService1..64`）也由同一脚本生成。

### 3.3 验收证据

| 项 | 结果 |
|---|---|
| `ComponentProxyStubs.kt` 类数 | **1200**（脚本统计） |
| manifest `<activity>` 元素 | **864**（1200 中的 8 个 activity 族 = 800，加上 64 个槽位入口页） |
| manifest `android:process` 属性 | **1328** |
| 构建 | `:core:compileDebugKotlin`、`:app:assembleDebug` 均通过 |
| 单测 | **148 个全绿**（新增 `StubRegistryTest` 8 个：族/槽数量、十六进制命名、类名、`stubId` 可逆、取模、反查、族序稳定） |

---

## 4 后续路线（R2 起）

| 轮次 | 内容 | 判定 |
|---|---|---|
| **R2** | `client` / `server` 分包对齐：把现有 `runtime` 里的类按 GBox 分层归位（`client`=请求侧、`server`=服务侧、`servicehook`=Binder 包装、`context`=Context 伪造、`reflect`=隐藏 API 桥） | 包结构与 §2.1 一一对应 |
| **R3** | **ActivityThread 托管**：桩 Activity 被系统启动后，在 `LaunchActivityItem`/`Instrumentation` 处把类替换为 guest 的 Activity（GBox 的接管方式） | `onActivityResult` / `launchMode` / 状态恢复可用 |
| **R4** | Service/Provider 接管：`StubService`/`StubContentProvider` → 容器服务端；跨进程走既有 Broker | guest Service 由系统绑定，Binder 身份正确 |
| **R5** | 系统服务 Hook 目录对齐：按 `p000`/`systemservice` 的清单补 Hook（PM/AM/AppOps/User/Location…） | 与 GBox 的 97 个 Hook 逐项对照表 |
| **R6** | `gms/proxy` 分层：把现有的完整性/账号/broker 代码收进 `engine/gms/proxy`，与 GBox 的 `gms/*` 一一对应 | 目录对照 + 单测保持全绿 |

每轮都执行同一套验收：**结构对照表 + 构建 + 单测 + （有真机时）真机项**。

---

## 5 本轮改动清单

| 文件 | 变更 |
|---|---|
| `core/src/main/java/com/tony/opengbox/core/engine/proxy/ComponentProxyStubs.kt` | 新增（生成）：1200 个组件桩 |
| `core/src/main/java/com/tony/opengbox/core/engine/proxy/StubComponents.kt` | 新增：桩基类 + `StubDispatch`（client/server 接口点） |
| `core/src/main/java/com/tony/opengbox/core/engine/proxy/StubRegistry.kt` | 新增：`stubId` / 类名 / 进程编码 |
| `core/src/main/java/com/tony/opengbox/core/runtime/SlotActivities.kt` | 重新生成：`Slot1..64Activity` |
| `core/src/main/java/com/tony/opengbox/core/runtime/crossproc/SlotServices.kt` | 重新生成：`SlotService1..64` |
| `core/src/main/AndroidManifest.xml` | 重新生成：64 进程 + 1200 组件桩声明 |
| `core/.../SlotProcesses.kt` | `COUNT = 64` |
| `core/.../AppRegistry.kt` | `MAX_SLOTS = 100` |
| `tools/gen_gbox_stubs.py` | 新增：结构生成器（可重跑，保证一致性） |
| `core/src/test/.../StubRegistryTest.kt` | 新增 8 个单测 |

---

## 6 小结

- GBox 的"1200 个组件桩 + 64 个槽位进程 + `stubId` 编码"已在我们的引擎里**逐项落地**，
  并且是**生成**的（脚本可重跑，不会手改漂移）；
- 桩基类的行为（不接管就 `finishAndRemoveTask`）与接管点（`StubDispatch`）也与 GBox 对齐；
- 真正让桩"接管" guest 组件的那一步（ActivityThread 托管）在 R3，属于下一轮工作，
  本轮只做结构，不改变现有运行路径（旧的 `ProxyActivity` 仍在用，功能不回退）。
