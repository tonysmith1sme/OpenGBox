# 第三十二部分 容器引擎结构对齐 GBox（R6：顶层包收编与最终对照表）

> 时间：2026-12-04
> R6 把最后 9 个顶层包并入 `engine/*`。至此**容器引擎的全部实现都在 `engine/` 下，
> 且每个包都能对到 GBox `com.vlite.sdk` 的一个具体包**。
> 顶层只剩 5 个"宿主业务"包（与 GBox 宿主 app 对应，不属于容器引擎）。

---

## 1 本轮搬迁（28 个文件）

| 旧包 | 新包 | 对应 GBox |
|---|---|---|
| `integrity/` | **`engine/gms/proxy/`** | `com.vlite.sdk.gms`（12，完整性/账号/broker） |
| `gmscompat/` | **`engine/gms/compat/`** | `com.vlite.sdk.compat`（16） |
| `gms/` | **`engine/gms/`** | `com.vlite.sdk.gms` |
| `access/` | **`engine/extension/access/`** | `com.vlite.sdk.extension`（3） |
| `overlay/` | **`engine/extension/overlay/`** | 同上 |
| `push/` | **`engine/extension/push/`** | 同上 |
| `util/` | **`engine/utils/`** | `com.vlite.sdk.utils`（36） |
| `model/` | **`engine/model/`** | `com.vlite.sdk.model`（14） |
| `antidetect/` | **`engine/utils/antidetect/`** | `com.vlite.sdk.utils`（反检测开关属工具层） |

脚本 `tools/align_engine_r6.py`：按**包前缀映射**移动文件（含 `.java`）、改 `package`、
并统一改写全库的 `import` 与全限定引用（50 个文件）。收尾脚本 `align_engine_r6_fix.py`
修掉 R4/R5 遗留的 `import ...core.runtime.*`（4 个文件）。

---

## 2 最终包对照表（GBox ↔ 我们）

| GBox `com.vlite.sdk.*` | 文件数 | 我们的包 | 文件数 |
|---|---|---|---|
| `proxy` | 28 | `engine/proxy` | 4 + 1200 桩类（1 文件） |
| `reflect` | 339 | `engine/reflect` | 1 |
| `systemservice` | 5 | `engine/systemservice` | 6 |
| `servicehook` | 10 | `engine/servicehook` | 7 + 64 槽位服务 |
| `client` | 58 | `engine/client` | 6 |
| `application` | 22 | `engine/application` | 2 |
| `server` | 169 | `engine/server/virtualservice` | 3 |
| `context` | 39 | `engine/context` | 1 |
| `jni` | 3 | `engine/jni` | 2 |
| `gms` | 12 | `engine/gms` + `engine/gms/proxy` | 2 + 9 |
| `compat` | 16 | `engine/gms/compat` | 3 |
| `extension` | 3 | `engine/extension/{access,overlay,push}` | 6 |
| `utils` | 36 | `engine/utils`（含 `antidetect`） | 2 + 2 |
| `model` | 14 | `engine/model` | 3 |
| `p000`（混淆 Hook 实现，242） | 242 | `engine/systemservice` 内实现（未拆分） | — |

**保留在顶层（不是容器引擎，对应 GBox 宿主 app 的包）**：

| 我们的顶层包 | 对应 GBox 宿主 |
|---|---|
| `installer/` | `com.gbox.android.installer` |
| `storage/` | `com.gbox.android.core`（数据/登记表） |
| `preset/` | `com.gbox.android.core`（预置包管理） |
| `store/` | `com.gbox.android.api`（商店管线） |
| `account/` | `com.gbox.android.accounts`（账号桥） |

理由：这五个包是"宿主业务"（装包、登记、预置、商店、账号），在 GBox 里位于
`com.gbox.android.*` 而不是 `com.vlite.sdk.*`；把它们留在顶层**正是结构对齐**的结果，
而不是遗漏。

---

## 3 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` / `:app:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ **151 个全绿** |
| `:app:assembleDebug` | ✅ |
| `engine/` 目录 | **13 个**：proxy、reflect、systemservice、servicehook、client、application、server、context、jni、gms、extension、utils、model |
| `engine/` 文件数 | **64**（+ 生成的 1200 桩类与 128 个槽位组件） |
| 顶层剩余 | 5 个宿主业务包（见 §2 说明） |

---

## 4 这六轮做了什么（汇总）

| 轮次 | 内容 | 结果 |
|---|---|---|
| R1 | 结构取证 + 1200 组件桩 + 64 槽位进程 + `stubId` 编码 | 结构骨架与 GBox 一致 |
| R2 | `reflect` / `systemservice` / `servicehook` 归位 | 三层落地 |
| R3 | `client` 分层 + `hook/` 清空 + ActivityThread 托管入口 | 托管机制就位 |
| R4 | `server/virtualservice`、`context`、`servicehook` 补全 | 三块归位 |
| R5 | `runtime/` 清零、`engine` 九层成型、manifest 类名同步 | 历史目录删除 |
| R6 | 顶层 9 包收编 + 最终对照表 | 引擎全部在 `engine/` 下 |

行为始终未变：**151 个单测从 R1 到 R6 一直全绿**，构建一路通过。

---

## 5 与"一模一样"的差距（剩余项）

| 项 | 说明 |
|---|---|
| 类数量级 | GBox 约 1000 个手写类（`reflect` 339、`p000` 242…），我们 64 个文件 + 生成类；**结构对齐 ≠ 实现等量** |
| `p000` 的 97 个 Hook | 我们只实现了 AM/account/notification/broker 等 4 处；R7 起按清单补 |
| ActivityThread 托管 | 机制就位（`InstrumentationProxy`），**开关未打开**，需真机验证 |
| 组件接管语义 | 桩已存在，但"桩 → guest"的完整生命周期（`onActivityResult`/`launchMode`/状态恢复）仍需真机验证 |
| GBox 私有实现 | `com.vlite.sdk.ad`/`openid`/`logger`/`trace` 等辅助包尚未建立对应物（非核心） |

---

## 6 R7 计划

1. **打开 ActivityThread 托管开关**并验证（需要真机；无设备则先做开关 + 回退策略 + 文档）；
2. 按 `p000`/`systemservice` 清单补系统服务 Hook（PM/AppOps/User/Location…），每补一个加一条对照；
3. `engine/logger`、`engine/trace` 两个辅助包补齐（与 GBox 的 3 + 3 个类对应）；
4. 维护"GBox 类 → 我们的类"细粒度对照表（按包逐条），作为结构一致的长期判据。

---

## 7 小结

六轮下来，**容器引擎的包结构已经与 GBox 的 `com.vlite.sdk` 一一对应**：
13 个 engine 子包、1200 组件桩、64 槽位进程、`stubId` 编码、manifest 声明方式全部对齐；
宿主业务包按 GBox 的真实归属留在顶层。剩下的差异是**实现体量**（类数量级、Hook 覆盖面）
与**真机验证**（托管开关），属于 R7 起的持续工作。
