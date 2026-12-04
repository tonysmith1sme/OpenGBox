# 第三十七部分 容器引擎结构对齐 GBox（R11：语义化优先级）

> 时间：2026-12-04
> R11 解决的是"**先动哪个服务**"这个问题：把观察层计数 + 改写风险变成可计算的排序，
> 而不是凭感觉挑一个去改写。

---

## 1 为什么需要这一步

R9 给 `package`/`user`/`location`/`telephony` 挂了观察层，但四个都不做语义改写。
下一步要做语义化时，直觉会说"`package` 最重要，先改它"——这是**危险的直觉**：
`package` 改错会让所有应用查不到包、装不上，而 `location` 改错只是定位漂移。

所以先把判断依据写成代码：

```
评分 = log2(调用次数 + 1) / 风险权重
风险权重：package/user = 4（高）、telephony = 2（中）、location = 1（低）
```

用 log 是为了避免"某服务被刷了几万次"直接压倒风险差异。

---

## 2 实现

| 组件 | 位置 | 职责 |
|---|---|---|
| `SemanticPriority`（纯逻辑） | `engine/systemservice/` | `RISK` 表、`score()`、`rank()`、`recommend()` |
| `SystemServiceTapInstaller.snapshot()` | 同上 | 观察计数快照（供排序） |
| `SystemServiceTapInstaller.recommendation()` | 同上 | 一行建议文字（设置页/日志） |

---

## 3 排序规则（单测锁定）

| 场景 | 期望结果 |
|---|---|
| 同调用次数（1000 vs 1000） | 低风险的 `location` 排在 `package` 前面 |
| 调用差距极大（1,000,000 vs 3） | 高风险的 `package` 也可以排第一 |
| 未登记服务名 | 不进候选（避免拿未知风险做决策） |
| 空数据 | 返回"暂无观察数据，无法决定语义化顺序" |
| 单调性 | 同一风险下，调用越多评分越高 |

---

## 4 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` / `:app:assembleDebug` | ✅ |
| `:core:testDebugUnitTest` | ✅ **171 个全绿**（新增 7 个：风险表覆盖、同次数比风险、大差距反转、未登记过滤、空数据提示、建议文字、单调性） |

---

## 5 R12 计划

1. 按 `recommendation()` 的输出，在真机观察一轮后决定第一个语义化服务（大概率是 `location`：风险最低、收益可验证）；
2. 语义化实现方式：`BinderTap` + handler 表（按 AIDL transaction code），只改参数/回包中的少量字段；
3. 每加一个语义 handler，`SystemServiceHooks` 的 status 从 `OBSERVE_ONLY` 升级为 `IMPLEMENTED`（单测会盯）；
4. ActivityThread 托管开关（需真机）。

---

## 6 小结

- R11 没有新增运行期行为，但把"下一步改什么"从口味问题变成了**可计算、可复核的排序**；
- 风险表本身也是 GBox `p000` 阅读的产物：改写面越大、依赖越广，权重越高；
- 171 个单测全绿，构建通过。
