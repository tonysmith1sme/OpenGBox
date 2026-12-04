# 第三十三部分 容器引擎结构对齐 GBox（R7：logger / event / trace / annotation 辅助包）

> 时间：2026-12-04
> R7 补齐 GBox 的四个辅助包。至此，GBox `com.vlite.sdk` 的**全部 20 个包**
> 在我们这里都有对应包（`ad`/`openid` 为商业特化，明确不建）。

---

## 1 本轮新增/搬迁

| GBox 包（文件数） | 我们的包 | 内容 |
|---|---|---|
| `logger`（3） | **`engine/logger`** | `Logger`：统一 tag（`OpenGBoxTrace`）、级别阈值、可替换 sink |
| `event`（5） | **`engine/event`** | `EngineEvent`（5 种桩/生命周期事件）+ `EngineEventBus`（按名/全局订阅、异常隔离） |
| `trace`（3） | **`engine/trace`** | `BinderTrace.kt` 从 `engine/gms/proxy` 迁入（`TraceSink`/`TraceSettings`/`TracingBinder`/`TracingConnection`） |
| `annotation`（4） | **`engine/annotation`** | `@StubComponent`、`@EngineInternal`、`@GuestClass`、`@ContainerDriven` |

**桩层不再直接耦合业务**：`StubDispatch.onStubActivityCreated` / `onStubServiceBind`
现在会向 `EngineEventBus` 发布 `StubActivityCreated` / `StubServiceBound` 事件，
这正是 GBox `com.vlite.sdk.event` 那一层的职责。

---

## 2 GBox 20 个包的对齐状态

| GBox 包 | 我们 | 状态 |
|---|---|---|
| `proxy`(28) | `engine/proxy` | ✅ |
| `reflect`(339) | `engine/reflect` | ✅ |
| `systemservice`(5) | `engine/systemservice` | ✅ |
| `servicehook`(10) | `engine/servicehook` | ✅ |
| `client`(58) | `engine/client` | ✅ |
| `application`(22) | `engine/application` | ✅ |
| `server`(169) | `engine/server/virtualservice` | ✅ |
| `context`(39) | `engine/context` | ✅ |
| `jni`(3) | `engine/jni` | ✅ |
| `gms`(12) | `engine/gms` + `engine/gms/proxy` | ✅ |
| `compat`(16) | `engine/gms/compat` | ✅ |
| `extension`(3) | `engine/extension/{access,overlay,push}` | ✅ |
| `utils`(36) | `engine/utils`（含 `antidetect`） | ✅ |
| `model`(14) | `engine/model` | ✅ |
| `logger`(3) | `engine/logger` | ✅ **R7** |
| `event`(5) | `engine/event` | ✅ **R7** |
| `trace`(3) | `engine/trace` | ✅ **R7** |
| `annotation`(4) | `engine/annotation` | ✅ **R7** |
| `ad`(1) | — | ⛔ 商业广告，本项目不做（写进文档而非建空包） |
| `openid`(1) | — | ⛔ OPPO HeyTap 账号桥，设备特化，未实现 |
| `p000`(242) | `engine/systemservice` 内实现 | 🟡 见下 |

`p000` 是混淆目录（97 个系统服务 Hook 的实现），GBox 用混淆包名承载；
我们的对应实现放在 `engine/systemservice`（具名类），**结构承接点是同一个**，
但 Hook 数量目前是 4 处 vs GBox 97 处——这是 R8 起的持续补齐工作。

---

## 3 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` / `:app:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ **158 个全绿**（新增 7 个：日志阈值/级别序/tag、事件按名订阅/全局订阅/异常隔离/退订） |
| `:app:assembleDebug` | ✅ |
| `engine/` 目录数 | **17**（proxy、reflect、systemservice、servicehook、client、application、server、context、jni、gms、extension、utils、model、**logger**、**event**、**trace**、**annotation**） |

---

## 4 R8 计划

1. 把引擎内散落的 `android.util.Log.i("OpenGBoxTrace", …)` 统一收敛到 `Logger`（结构一致性 + 可降级）；
2. 按 `p000` 清单补系统服务 Hook：`IPackageManager`、`IAppOpsService`、`IUserManager`、`ILocationManager` 等，
   每补一个就在对照表加一行；
3. 打开 ActivityThread 托管开关（需要真机）。

---

## 5 小结

- R7 之后 GBox 的 **20 个包全部有对应**（`ad`/`openid` 明确标注为不做的商业/设备特化项）；
- 新增的 logger/event/trace/annotation 不是"占位包"：事件总线已接进桩层，
  日志有统一入口与可替换 sink，trace 包承接了真实的 Binder 抓包；
- 158 个单测全绿，构建通过 —— 结构继续对齐，行为继续不变。
