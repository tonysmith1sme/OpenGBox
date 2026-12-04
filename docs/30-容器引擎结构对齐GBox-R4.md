# 第三十部分 容器引擎结构对齐 GBox（R4：server / context / servicehook 归位）

> 时间：2026-12-04
> R4 把"宿主侧服务端"、"Context 伪造链"、"Binder 包装"三块按 GBox 的分层搬到位。
> 至此 7 个 GBox 分层里已有 6 个在我们这里有真实落点。

---

## 1 本轮搬迁（物理移动）

| 类 | 从 | 到 | 对应 GBox |
|---|---|---|---|
| `GuestActivityHost` | `runtime/` | **`engine/server/virtualservice/`** | `com.vlite.sdk.server.virtualservice`（145 类） |
| `GuestServiceHost` | `runtime/` | **`engine/server/virtualservice/`** | 同上 |
| `GuestProviderHost` | `runtime/` | **`engine/server/virtualservice/`** | 同上 |
| `GuestContext` | `runtime/` | **`engine/context/`** | `com.vlite.sdk.context`（39 类） |
| `BinderBridge`（`IdentityScope`/`ParcelPatch`/`RewritingBinder`/`IntegrityForwarder`） | `integrity/` | **`engine/servicehook/`** | `com.vlite.sdk.servicehook`（10 类） |

搬迁脚本：`tools/align_engine_r4.py`（移动 + 改 package + 修全限定引用 + 补 import）。
本轮补 import 的方式与 R3 略有不同：搬迁文件自身还需要引用**留在原包**的类型
（`GuestAppRuntime`、`Runtime/GuestAppInstance` 等），所以对 5 个搬迁文件追加了
`import com.tony.opengbox.core.runtime.*` / `engine.client.*` / `integrity.*` 等星号导入。

---

## 2 当前结构（R4 后）

```
core/.../engine/
├── proxy/                  R1  1200 组件桩 + StubRegistry（GBox proxy 28）
├── reflect/                R2  HiddenApi/FrameworkProxy（GBox reflect 339）
├── systemservice/          R2-R3 GuestIntentRouter、AmHook（GBox systemservice 5）
├── servicehook/            R2-R4 BinderTap、BinderBridge（GBox servicehook 10）
├── client/                 R3  GuestLoader/GuestNativeLibs/GuestStorage/DeviceEnvInjector/ActivityThreadCompat（GBox client 58）
├── application/            R3  LaunchClassResolver、InstrumentationProxy（GBox application 22）
├── server/virtualservice/  R4  GuestActivityHost/GuestServiceHost/GuestProviderHost（GBox server 169）
└── context/                R4  GuestContext（GBox context 39）
```

`runtime/` 里还剩的是**尚未归类**的部分（R5 处理）：

| 文件 | 计划归位 |
|---|---|
| `ProxyActivity`、`SlotActivities`、`SlotProcesses`、`ProcessSlotStore`、`ContainerRuntime` | `engine/proxy` |
| `GuestAppInstance`（含 `GuestAppRuntime`） | `engine/client` |
| `NativeIo`、`GuestPathRules` | `engine/jni` |
| `NotificationBridge`、`BadgePusher`、`ShortcutPublisher` | `engine/systemservice` |
| `crossproc/*`（Protocol/Agent/SlotServices/Broker/Client/DeathWatch） | `engine/servicehook` |

注：`crossproc/SlotServices` 的类名写在 **manifest** 里（`.runtime.crossproc.SlotServiceN`），
搬家需要同时重跑 `tools/gen_gbox_stubs.py`，因此放到 R5 一起做。

---

## 3 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ **151 个全绿**（与 R3 完全一致） |
| `:app:assembleDebug` | ✅ |
| 搬迁引用修复 | 全限定引用 3 个文件、补 import 9 + 5 个文件 |
| `engine/` 分层 | 8 个目录（proxy / reflect / systemservice / servicehook / client / application / server/virtualservice / context） |

---

## 4 GBox 分层覆盖度

| GBox 分层 | 文件数 | 我们的落点 | 覆盖 |
|---|---|---|---|
| `proxy` | 28 | `engine/proxy` | ✅ |
| `reflect` | 339 | `engine/reflect` | ✅ |
| `systemservice` | 5 | `engine/systemservice` | 🟡（通知/账号待搬） |
| `servicehook` | 10 | `engine/servicehook` | 🟡（crossproc 待搬） |
| `client` | 58 | `engine/client` | 🟡（GuestAppInstance 待搬） |
| `application` | 22 | `engine/application` | 🟡（仅托管入口） |
| `server` | 169 | `engine/server/virtualservice` | 🟡（三个 Host 已到位） |
| `context` | 39 | `engine/context` | 🟡（GuestContext；PM 应答层待搬） |
| `gms` / `compat` / `p000` / `utils` / `trace` | 12/16/242/36/3 | — | ⬜ R5-R6 |

---

## 5 R5 计划

1. `runtime/` 剩余文件全部归位（见 §2 表格），并重跑 `gen_gbox_stubs.py` 同步 manifest；
2. `gmscompat/GuestPackageManager` → `engine/context`（GBox 的 PM 伪造链）；
3. `engine/jni`：`NativeIo` + `GuestPathRules`；
4. 打开 ActivityThread 托管开关 + 真机验证（R3 遗留）。

---

## 6 小结

- R4 之后，GBox 的 8 个核心分层在我们这里**都有真实目录与真实类**；
- 仍然"留白"的是 `gms`/`compat`/`p000`/`utils`/`trace` 与 `runtime/` 的残余文件，属于 R5-R6；
- 151 个单测与构建结果和前几轮完全一致 —— 结构在变，行为没变。
