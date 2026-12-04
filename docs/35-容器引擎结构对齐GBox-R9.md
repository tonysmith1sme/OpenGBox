# 第三十五部分 容器引擎结构对齐 GBox（R9：系统服务观察层）

> 时间：2026-12-04
> R9 把 GBox `p000` 名单里尚未语义化的四个服务（`package`/`user`/`location`/`telephony`）
> 挂上**观察层**：转发 + 计数 + 预留改写点。覆盖率从 2/6 变成 6/6（语义实现 2、观察层 4）。

---

## 1 为什么先做观察层而不是直接改写

GBox 在 `p000` 里对这些服务做语义改写（伪造 PM 应答、位置、telephony 信息）。
我们分两步走：

1. **观察层**（本轮）：把真实 binder 包一层 `BinderTap`，原样转发 + 计数 + 日志；
2. **语义层**（后续）：只有当日志证明某服务真被高频调用、且需要伪造时，才加 handler。

理由很实际：语义改写出错的表现是"某个系统 API 静默失效"，没有计数与日志几乎无法定位。

**关键实现细节**：`BinderTap` 新增 `descriptor = null` 语义 —— 描述符直接透传真实 binder 的
`getInterfaceDescriptor()`，因此客户端 `asInterface()` 的描述符校验不会失败。这是观察层"零风险"的前提。

---

## 2 实现

| 组件 | 位置 | 职责 |
|---|---|---|
| `SystemServiceTapInstaller` | `engine/systemservice/` | 对指定服务挂观察层：读真实 binder → `BinderTap` → 写回 `ServiceManager.sCache`；记录每服务调用计数 |
| `BinderTap`（增强） | `engine/servicehook/` | `descriptor: String?`（null = 透传）+ `observer: ((Int) -> Unit)?`（每个 transaction 计数） |
| `SystemServiceHooks`（扩展） | `engine/systemservice/` | 新增 `OBSERVE_ONLY` 状态、`observeOnly()`、`observeTargets()`、`coverageBreakdown()` |
| `ContainerEngine.installFrameworkHooks` | 顶层 | 在 AM/账号/通知之后安装观察层，结果存 `serviceTapStatus()` |

---

## 3 Hook 覆盖率（GBox `p000` 口径）

| 服务 | 状态 | 归属 |
|---|---|---|
| `activity` | ✅ IMPLEMENTED | `AmHook` |
| `notification` | ✅ IMPLEMENTED | `NotificationBridge` |
| `package` | 🟡 OBSERVE_ONLY | `SystemServiceTapInstaller`（语义应答仍由 `GuestPackageManager`） |
| `user` | 🟡 OBSERVE_ONLY | 同上 |
| `location` | 🟡 OBSERVE_ONLY | 同上 |
| `telephony` | 🟡 OBSERVE_ONLY | 同上 |

`coverage()` = **6/6 已接管**（语义 2 + 观察 4）；`coverageBreakdown()` = `(2, 6, 6)`。

---

## 4 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` / `:app:assembleDebug` | ✅ |
| `:core:testDebugUnitTest` | ✅ **164 个全绿**（观察层目标清单 + 覆盖率拆分断言） |
| 单测锁定的契约 | `observeTargets() == [package, user, location, telephony]`；`coverageBreakdown() == (2,6,6)` |
| 计数可观测 | `serviceTapStatus()` 返回已挂服务与失败列表；每服务 `callCount()` 可查 |

---

## 5 真机验收项（下次上机）

| # | 动作 | 期望 |
|---|---|---|
| 1 | 启动任一容器应用 | 日志 `观察层已挂载：package/user/location/telephony`（能挂几个挂几个） |
| 2 | 应用调用 PM/位置/telephony | 日志出现 `<service> ← code=N`，应用功能不受影响 |
| 3 | 设置页/日志 | `system taps: 已挂 4/4（package,user,location,telephony）` |
| 4 | 失败机型 | 明确记录 `SystemServiceTap 失败：…`，而不是静默 |

---

## 6 R10 计划

1. 观察层数据回流：把 `callCount()` 汇总进设置页（哪个服务被调得最多），为"是否值得语义化"提供依据；
2. 按数据决定第一个语义化的服务（最可能是 `package` 的 `getPackageInfo` 之外的查询，如 `getInstalledPackages`）；
3. `engine/systemservice` 内按 GBox `p000` 的文件粒度建立"服务 → 实现类"细表；
4. 打开 ActivityThread 托管开关（需真机）。

---

## 7 小结

- 四个服务挂上观察层后，GBox `p000` 名单 **6/6 都有我们的实现**（2 语义 + 4 观察）；
- 观察层是**零语义风险**的（描述符透传 + 原样转发），但拿到了真实的调用计数与 code 分布；
- 164 个单测全绿，构建通过。
