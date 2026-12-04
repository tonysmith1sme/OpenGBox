# 第三十四部分 容器引擎结构对齐 GBox（R8：日志收敛与 Hook 登记表）

> 时间：2026-12-04
> R8 做两件事：把引擎内日志统一到 `engine/logger`；把 GBox `p000` 的服务名清单
> 固化成 `SystemServiceHooks` 登记表（已实现/缺失一目了然），作为后续补齐的验收凭证。

---

## 1 日志收敛

`android.util.Log.x("OpenGBoxTrace", …)` → `Logger.x(…)`，涉及 8 个文件：

| 文件 | 层 |
|---|---|
| `engine/proxy/ProxyActivity.kt` | proxy |
| `engine/application/InstrumentationProxy.kt` | application |
| `engine/servicehook/ContainerBrokerService.kt`、`SlotServices.kt` | servicehook |
| `engine/gms/proxy/IntegrityBindInterceptor.kt` | gms |
| `engine/extension/access/*`、`extension/overlay/FloatingDockService.kt` | extension |

收益：统一 tag、统一级别阈值（release 可整体降级）、可替换 sink（真机抓协议时可写文件），
且不再有"有的地方用 Log、有的地方用 Logger"的双轨。

脚本 `tools/align_engine_r8.py`：正则替换 + 自动补 `import …engine.logger.Logger`（可重跑）。

---

## 2 系统服务 Hook 登记表（`SystemServiceHooks`）

**证据**（`.analysis/jadx/.../com/vlite/sdk/p000` 反编译结果，直接出现的服务名字符串）：
`activity`、`package`、`user`、`location`、`notification`、`telephony`。

| 服务 | GBox | 我们（R8 时点） | 状态 |
|---|---|---|---|
| `activity` | Hook | `engine/systemservice/AmHook`（AM/ATMS 代理 + 槽位路由） | ✅ 已实现 |
| `notification` | Hook | `engine/systemservice/NotificationBridge`（BinderTap + 重发） | ✅ 已实现 |
| `package` | Hook | 自建 `GuestPackageManager`（应答层，不在服务层） | ⬜ 缺服务层 Hook |
| `user` | Hook | — | ⬜ 缺 |
| `location` | Hook | — | ⬜ 缺 |
| `telephony` | Hook | — | ⬜ 缺 |
| （`account`） | `accounts` 服务 | `engine/gms` 的账号注入 | ✅ 已实现（不在 p000 名单内但等价） |
| （GMS broker） | `gms/proxy` | `engine/gms/BrokerGateway` | ✅ 已实现 |

覆盖率：**2/6**（p000 名单口径），加上 account/broker 共 4 处已接管。

`SystemServiceHooks` 提供：`ENTRIES`、`implemented()`、`missing()`、`coverage()`、`summary()`，
设置页/日志可直接引用；单测锁定"GBox 名单必须条条有记录"。

---

## 3 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` / `:app:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ **163 个全绿**（新增 5 个：名单完整性、已实现项有归属、缺失项占位、覆盖率一致、摘要含全部服务名） |
| `:app:assembleDebug` | ✅ |
| 日志双轨 | 已消除（engine 内 8 个文件统一到 `Logger`） |

---

## 4 R9 计划

1. 实现 `package` 服务的**观察层 Hook**（`BinderTap` 转发 + 计数 + 预留改写点）：
   风险最低、能立刻验证"服务层拦截"通路；语义改写仍留给 `GuestPackageManager`；
2. 继续 `user` / `location` / `telephony`（按同模式：先转发观察，再逐步加语义）；
3. 每补一个服务，`SystemServiceHooks.ENTRIES` 的 status 与 `coverage()` 同步更新（单测会盯）；
4. 打开 ActivityThread 托管开关（需要真机）。

---

## 5 小结

- 引擎现在**只有一套日志**（`Logger`），结构上不再有旁路；
- GBox 的 Hook 清单第一次被**固化成代码内的登记表**，覆盖率 2/6 明确可见，
  后续每轮补齐都能在单测里体现；
- 163 个单测全绿，构建通过。
