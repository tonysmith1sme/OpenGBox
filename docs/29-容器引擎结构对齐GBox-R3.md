# 第二十九部分 容器引擎结构对齐 GBox（R3：client 分层与 ActivityThread 托管入口）

> 时间：2026-12-04
> R3 两件事：把 guest 侧类搬进 `engine/client` 并按 GBox 分层归位 `AmHook`；
> 落地 **ActivityThread 托管**的入口（`InstrumentationProxy`），让"桩 → guest Activity"
> 的类替换机制真正存在。

---

## 1 本轮搬迁（物理移动）

| 类 | 从 | 到 | 对应 GBox |
|---|---|---|---|
| `GuestLoader` | `runtime/` | **`engine/client/`** | `com.vlite.sdk.client`（guest 侧） |
| `GuestNativeLibs` | `runtime/` | **`engine/client/`** | 同上 |
| `GuestStorage` | `runtime/` | **`engine/client/`** | 同上 |
| `DeviceEnvInjector` | `runtime/` | **`engine/client/`** | 同上 |
| `ActivityThreadCompat` | `runtime/` | **`engine/client/`** | `com.vlite.sdk.application`（ActivityThread 桥） |
| `AmHook` | `hook/` | **`engine/systemservice/`** | `com.vlite.sdk.systemservice` |

搬迁仍由脚本 `tools/align_engine_r3.py` 完成（改 `package`、修全限定引用、
补 `import ...engine.client.*` / `...engine.systemservice.*`），**行为零变化**。

搬迁后 `hook/` 目录**已清空**（`AmHook` 是最后一员）。

---

## 2 ActivityThread 托管：把"桩 → guest"的入口做出来

### 2.1 GBox 的做法（反编译取证）

`com.vlite.sdk.application`（22 个类）里的 `InstrumentationProxy`：
桩 Activity 被 AMS 拉起时，`ActivityThread` 调
`Instrumentation.newActivity(classLoader, stubClassName, intent)`，
它在这里把类名换成 guest 真正的 Activity 类并改用 guest 的 ClassLoader。
这样 guest 的 Activity 是**系统创建**的 —— `mToken` 真实、任务栈真实、`onActivityResult` 可用。

### 2.2 我们的实现

```
core/src/main/java/com/tony/opengbox/core/engine/application/
├── LaunchClassResolver.kt   ← 纯逻辑：桩类名 + intent extras → guest 类名
└── InstrumentationProxy.kt  ← Instrumentation 代理 + ActivityThreadHook（安装器）
```

**`LaunchClassResolver`（纯逻辑，可单测）**

```kotlin
resolve(stubClassName, intent) → guestClassName?   // 只认 ComponentProxyStubs$* 这样的桩
guestPackage(intent)          → String?            // 换 ClassLoader 用
isStub(className)             → Boolean
```

**`InstrumentationProxy`**

| 关注点 | 处理 |
|---|---|
| 安装 | `ActivityThreadHook.install(context)`：反射读 `ActivityThread.mInstrumentation`，换成代理（幂等） |
| 状态 | 构造时把原对象的 `mThread` / `mInstrContext` / `mAppContext` / `mComponent` 复制到自身 —— 否则继承来的隐藏方法（`execStartActivity` 等）会 NPE |
| 类替换 | `newActivity` 里用 `LaunchClassResolver` 判断；命中则用 `GuestAppRuntime` 的 guest ClassLoader 加载并 `base.newActivity(...)` |
| 生命周期 | `callActivityOnCreate/Start/Resume/Pause/Stop/Destroy/Restart/SaveInstanceState/RestoreInstanceState/NewIntent/UserLeaving` 全部**显式转发**给原对象 |
| 失败 | 任何一步失败都退回 `base.newActivity(...)`，并打日志（不因容器问题让宿主崩） |

### 2.3 为什么默认不自动安装

`InstrumentationProxy` 的语义替换风险很高（生命周期、令牌、任务栈都依赖它），
没有真机回归前不应默认开启。因此本轮只交付：
- **机制**（可安装、可回退）；
- **纯逻辑**（类名解析，已单测）；
- 安装点留给 R4：由 `Application.onCreate` / `ContainerEngine` 按开关调用，
  并配合真机验证（`onActivityResult`、`launchMode`、状态恢复）。

---

## 3 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ **151 个全绿**（R2 的 148 + 新增 3 个 `LaunchClassResolverTest`） |
| `:app:assembleDebug` | ✅ |
| 搬迁引用修复 | 全限定引用 5 个文件、补 import 11 个文件，编译一次通过 |
| `engine/` 目录 | `proxy`（R1）、`reflect`、`systemservice`、`servicehook`（R2）、**`client`**、**`application`**（R3） |
| `hook/` 目录 | 已清空 |

---

## 4 结构对齐总览（R3 后）

| GBox 分层 | 我们的包 | 状态 |
|---|---|---|
| `proxy`（28） | `engine/proxy` | ✅ R1 |
| `reflect`（339） | `engine/reflect` | ✅ R2 |
| `systemservice`（5） | `engine/systemservice` | 🟡 R2-R3（路由 + AmHook；通知/账号待搬） |
| `servicehook`（10） | `engine/servicehook` | 🟡 R2（BinderTap；BinderBridge 待搬） |
| `client`（58） | `engine/client` | 🟡 R3（loader/nativeLibs/storage/deviceEnv 已搬） |
| `application`（22） | `engine/application` | 🟡 R3（Instrumentation 代理 + 托管入口） |
| `server`（169） | `runtime/`（待拆） | ⬜ R4 |
| `context`（39） | `runtime/GuestContext`、`gmscompat` | ⬜ R4 |
| `gms`（12）、`compat`（16） | `integrity/*`、`gms/*` | ⬜ R6 |

---

## 5 R4 计划

1. `engine/server/{virtualservice,customservice,proxy}` 拆分：`GuestActivityHost`、`GuestServiceHost`、
   `GuestProviderHost`、`crossproc/*` 归位；
2. `engine/context`：`GuestContext`、`GuestPackageManager` 归位；
3. **打开 ActivityThread 托管开关**并做真机验证（`onActivityResult` / `launchMode` / 状态恢复），
   验证不过则保持默认关闭；
4. `engine/servicehook` 补齐 `BinderBridge`（身份改写/转发）。

---

## 6 小结

- R3 把"guest 侧"从 `runtime` 里拆了出来，并把 `hook/` 彻底搬空；
- 更重要的是：**ActivityThread 托管不再是纸上方案** —— `InstrumentationProxy` +
  `ActivityThreadHook` + `LaunchClassResolver` 已经就位，只差开关与真机验证；
- 151 个单测与构建结果与 R2 对齐，搬迁没有引入任何行为变化。
