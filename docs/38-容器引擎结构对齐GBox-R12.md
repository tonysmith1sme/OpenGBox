# 第三十八部分 容器引擎结构对齐 GBox（R12：transaction code 直方图）

> 时间：2026-12-04
> R12 补上语义化的**最后一块前置数据**：每个系统服务被调用的 transaction code 分布。
> 有了它，"改写哪个方法"不再靠猜。

---

## 1 为什么需要直方图

R9 的观察层能回答"`package` 被调了 5 万次"，但**语义化必须落到具体 code**：
`BinderTap` 的 handler 是按 `transaction code` 挂的。
没有 code 分布就只能猜 —— 猜错的后果是改坏了别的方法（例如把 `getPackageInfo` 的
回包格式套到 `getInstalledPackages` 上），而且很难发现。

R12 之后，语义化流程变成一条可执行链：

```
观察一轮 → histogram.top("package", 5) → 拿到真实高频 code
        → 在反编译的 AIDL（I*.java 的 TRANSACTION_* 常量）里查 method 名
        → 只改那个方法的入参/回包
```

---

## 2 实现

| 组件 | 位置 | 职责 |
|---|---|---|
| `CodeHistogram`（纯逻辑） | `engine/systemservice/` | `record(service, code)`、`total()`、`codeCount()`、`top(n)`（频次降序、同频按 code 升序）、`snapshot()`、`summary()` |
| `SystemServiceTapInstaller` | 同上 | 观察回调里同时喂计数与直方图；新增 `codeHistogram()`、`topCodes(service)` |

---

## 3 验收证据

| 项 | 结果 |
|---|---|
| `:core:compileDebugKotlin` / `:app:assembleDebug` | ✅ |
| `:core:testDebugUnitTest` | ✅ **177 个全绿**（新增 6 个：总数/code 数、高频降序、同频稳定、未知服务、快照与摘要、清空归零） |

单测锁定的排序规则：**频次降序、同频按 code 升序** —— 保证同样的观察数据在两次运行里
给出同样的"第一候选"，否则语义化决策会抖动。

---

## 4 R13 计划

1. 真机观察一轮，用 `topCodes("package")` / `topCodes("location")` 取真实 code；
2. 对照反编译的 `I*.java` 常量表把 code 映射到方法名，落成 `SemanticHandler` 表；
3. 第一个语义 handler 建议做 `location`（风险最低），把 `getLastLocation` 类调用改写成
   容器伪造的位置；
4. 每加一个 handler，`SystemServiceHooks` 从 `OBSERVE_ONLY` 升 `IMPLEMENTED`（单测会盯）。

---

## 5 小结

- R12 没有改任何运行期语义，只增加了一层**观测精度**（服务 → code → 频次）；
- 这一层是语义化的必要条件：没有它，改写就是盲改；
- 177 个单测全绿，构建通过。
