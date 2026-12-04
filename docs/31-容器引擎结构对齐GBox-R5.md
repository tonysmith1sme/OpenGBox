# 第三十一部分 容器引擎结构对齐 GBox（R5：runtime 清零，engine 九层成型）

> 时间：2026-12-04
> R5 把 `runtime/` 里的**最后 15 个文件**全部搬进 `engine/*`，`runtime/` 与 `hook/`
> 两个历史目录被删除。至此引擎实现**全部**位于 GBox 对应的分层目录里。

---

## 1 本轮搬迁

| 类 | 到 | 对应 GBox |
|---|---|---|
| `ProxyActivity`、`SlotProcesses`、`ProcessSlotStore`、`ContainerRuntime`、`SlotActivities`(64 个入口页) | **`engine/proxy/`** | `com.vlite.sdk.proxy`（28） |
| `GuestAppInstance`（含 `GuestAppRuntime`） | **`engine/client/`** | `com.vlite.sdk.client`（58） |
| `NativeIo`、`GuestPathRules` | **`engine/jni/`** | `com.vlite.sdk.jni`（3） |
| `NotificationBridge`、`BadgePusher`、`ShortcutPublisher` | **`engine/systemservice/`** | `com.vlite.sdk.systemservice`（5） |
| `crossproc/*`（`CrossProcProtocol`/`ProcessAgent`/`CrossProcessBroker`+`ContainerBrokerService`/`CrossProcClient`/`DeathWatch`）+ `SlotServices`（64 个槽位服务） | **`engine/servicehook/`** | `com.vlite.sdk.servicehook`（10） |

搬迁脚本：`tools/align_engine_r5.py`（移动 + 改 package + 修全限定引用 18 个文件 + 补 import 27 个文件），
收尾脚本 `align_engine_r5_fix.py` / `align_engine_r5_fix2.py`（槽位类落位、manifest 类名更新、测试里的类名常量）。

### manifest 同步

槽位组件类名从 `.runtime.SlotNActivity` / `.runtime.crossproc.SlotServiceN` 改为
`.engine.proxy.SlotNActivity` / `.engine.servicehook.SlotServiceN`，
由 `tools/gen_gbox_stubs.py` 重新生成（1200 个组件桩声明保持不变）。

---

## 2 当前结构（R5 后，engine 九层）

```
core/.../engine/
├── proxy/                  组件桩 1200 + 槽位入口页 64 + ProxyActivity + 槽位分配表（GBox proxy 28）
├── reflect/                HiddenApi / FrameworkProxy（GBox reflect 339）
├── systemservice/          GuestIntentRouter、AmHook、NotificationBridge、Badge、Shortcut（GBox systemservice 5）
├── servicehook/            BinderTap、BinderBridge、crossproc 全家 + 槽位服务 64（GBox servicehook 10）
├── client/                 GuestLoader/NativeLibs/Storage/DeviceEnv/ActivityThreadCompat/GuestAppInstance（GBox client 58）
├── application/            LaunchClassResolver、InstrumentationProxy（GBox application 22）
├── server/virtualservice/  GuestActivityHost / GuestServiceHost / GuestProviderHost（GBox server 169）
├── context/                GuestContext（GBox context 39）
└── jni/                    NativeIo、GuestPathRules（GBox jni 3）
```

历史目录 **`runtime/` 与 `hook/` 已删除**。

仍不在 `engine/` 下的（R6 处理）：

| 包 | 计划 |
|---|---|
| `integrity/`（策略、扫描、回调、身份、Broker 网关） | → `engine/gms/proxy` |
| `gms/`、`gmscompat/`（GmsEnvironment、GuestPackageManager、GmsResolver） | → `engine/gms`、`engine/context` |
| `access/`、`overlay/`、`push/` | → `engine/extension`（GBox 的 `extension` 3 个类） |
| `installer/`、`storage/`、`model/`、`preset/`、`store/`、`util/`、`antidetect/`、`account/` | → 保留顶层或并入 `engine/utils`（R6 决策） |

---

## 3 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ **151 个全绿** |
| `:app:assembleDebug` | ✅ |
| `engine/` 目录 | **9 个**（proxy / reflect / systemservice / servicehook / client / application / server / context / jni） |
| 组件桩 | 代码 1200 个类、manifest 1200 条声明（与 GBox 的 12 族 × 100 一致） |
| `runtime/`、`hook/` | 已删除（0 文件） |

---

## 4 R6 计划

1. `integrity/*` → `engine/gms/proxy`（GBox `gms` 12 个类：完整性/账号/broker 都在这一层）；
2. `gmscompat/GuestPackageManager` + `GmsResolver` → `engine/context` / `engine/gms`；
3. `access` / `overlay` / `push` → `engine/extension`；
4. 顶层 `installer`/`storage`/`model`/`preset`/`store`/`util`/`antidetect`/`account` 与 GBox 的
   `utils`(36)/`model`(14)/`logger`(3)/`trace`(3) 对齐（保留或归并，形成最终对照表）；
5. 打开 ActivityThread 托管开关 + 真机验证（R3 遗留，需要设备）。

---

## 5 小结

- R5 之后，"我们自己的实现在哪"这个问题有了唯一答案：**`engine/` 下按 GBox 分层**；
- 结构变化很大（15 个文件 + 128 个槽位类 + manifest 类名），但**行为零变化**：
  151 个单测与构建结果与前几轮完全一致；
- 剩下的是把周边包（GMS/扩展/工具）也并入同一套分层，属于 R6。
