# 第二十八部分 容器引擎结构对齐 GBox（R2：包分层归位）

> 时间：2026-12-04
> R1 完成了"组件桩 + 槽位进程"的结构落地；R2 做**包分层**：把我们的实现按
> GBox `com.vlite.sdk` 的分层重新归位，并用脚本保证可重跑、引用不漂移。

---

## 1 GBox 的分层与我们的目标包

| GBox 包（反编译取证） | 文件数 | 职责 | 我们的目标包 |
|---|---|---|---|
| `client` | 58 | guest 侧：把组件请求发给服务端 | `engine/client`（R3-R4） |
| `server` | 169 | 服务端：virtualservice / customservice / proxy | `engine/server/*`（R3-R4） |
| `proxy` | 28 | 组件桩、系统组件代理 | `engine/proxy`（**R1 已完成**） |
| `reflect` | 339 | 隐藏 API 反射桥 | `engine/reflect`（**R2 完成**） |
| `systemservice` | 5 | 系统服务 Hook 入口 | `engine/systemservice`（**R2 开始**） |
| `servicehook` | 10 | Binder 包装/解包 | `engine/servicehook`（**R2 开始**） |
| `context` | 39 | Context 伪造链 | `engine/context`（R4） |
| `application` | 22 | Application/Instrumentation 代理 | `engine/application`（R3） |
| `gms` | 12 | GMS 代理 | `engine/gms`（R6） |
| `compat` | 16 | 版本兼容 | `engine/compat`（R6） |
| `p000` | 242 | 混淆的 Hook 实现 | `engine/systemservice` 内部（R5） |
| `jni` / `logger` / `trace` / `utils` / `model` | 3/3/3/36/14 | 支撑 | 同名对齐（R6） |

---

## 2 本轮完成的搬迁

| 文件 | 从 | 到 | 对应 GBox |
|---|---|---|---|
| `HiddenApi.kt`（`HiddenApi` + `FrameworkProxy`） | `hook/` | **`engine/reflect/`** | `com.vlite.sdk.reflect`（339 个类的反射桥） |
| `GuestIntentRouter.kt`（`IntentSpec`/`IntentRoute`/`GuestIntentRouter`） | `hook/` | **`engine/systemservice/`** | `com.vlite.sdk.systemservice`（AM 路由） |
| `BinderTap.kt` | `hook/` | **`engine/servicehook/`** | `com.vlite.sdk.servicehook`（Binder 包装） |

`hook/AmHook.kt` 暂留原包：它是"系统服务 Hook 的入口"，在 R3 与 ActivityThread
托管改造一起搬进 `engine/systemservice`，避免这一轮同时改动行为。

搬迁后 `hook/` 目录只剩 `AmHook.kt`，其余都已按 GBox 分层归位。

---

## 3 搬迁是怎么保证不漂移的

新增 `tools/align_engine_r2.py`，做三件事（可重跑）：

1. 移动文件并改写 `package` 声明；
2. 全库扫描 `com.tony.opengbox.core.hook.<Moved>` 这类**全限定引用**，改到新包
   （本轮命中：`ContainerEngine`、`NotificationBridge`、`AccountServiceInjector`、
   `GuestIntentRouterTest`）；
3. 给引用方补 `import com.tony.opengbox.core.engine.<layer>.*`
   （本轮命中：`AmHook`、`NotificationBridge`、`AccountServiceInjector`、
   `ContainerEngine`、`GuestIntentRouterTest`）。

脚本只做"位置"变更，不改任何逻辑 —— 因此验收方式很硬：
**148 个单测必须继续全绿 + 构建通过**。

---

## 4 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ **148 个全绿**（含 `StubRegistryTest`、`GuestIntentRouterTest` 等） |
| `:app:assembleDebug` | ✅ |
| 目录结构 | `engine/{proxy,reflect,systemservice,servicehook}` 四个 GBox 对应包就位 |
| `hook/` 残留 | 仅 `AmHook.kt`（R3 搬迁） |

---

## 5 R3 起的计划（不变）

| 轮次 | 内容 |
|---|---|
| R3 | `engine/client` + `engine/server/virtualservice` 分包；`AmHook` 归位；**ActivityThread 托管**（桩 → guest Activity 替换） |
| R4 | Service/Provider 接管进 `engine/server`；`engine/context`（Context 伪造链）归位 |
| R5 | `engine/systemservice` 补 Hook 清单（对照 `p000` 的 97 个） |
| R6 | `engine/gms/proxy`（完整性/账号/broker）、`engine/compat`、`engine/utils`、`engine/trace` 归位 |

---

## 6 小结

- R2 把三个高信号的类真正搬进了 GBox 对应的包（`reflect` / `systemservice` / `servicehook`），
  并留下可重跑的搬迁脚本与"测试必须全绿"的验收口径；
- 搬迁全过程中**行为零变化**：148 个单测与构建结果与 R1 完全一致；
- 结构对齐现在是"每个 GBox 分层都有对应的落地位置"，而不是纸面对照。
