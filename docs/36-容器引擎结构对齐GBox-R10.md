# 第三十六部分 容器引擎结构对齐 GBox（R10：Hook 覆盖率可视化）

> 时间：2026-12-04
> R10 把 R9 的 Hook 覆盖率与观察层状态**摆到界面上**：设置页新增"系统服务 Hook 覆盖"一行，
> 直接显示 `activity/notification`（语义）与 `package/user/location/telephony`（观察层）的挂载结果。

---

## 1 改动

设置页新增一行（`SettingsScreen`）：

```
系统服务 Hook 覆盖
系统服务 Hook：6/6（GBox 清单：activity/package/user/location/notification/telephony）
观察层：package,user,location,telephony
```

- 数据来自 `SystemServiceHooks.summary()`（纯逻辑，单测已锁定）与
  `ContainerEngine.serviceTapStatus()`（R9 的安装结果，含失败列表）；
- 挂载发生在容器页启动时（`installFrameworkHooks`），所以首页未启动过容器应用时会显示"未挂载"——
  这是真实状态，不做假数据。

---

## 2 验收证据

| 项 | 结果 |
|---|---|
| `:app:compileDebugKotlin` | ✅ |
| `:core:testDebugUnitTest` | ✅ 164 个全绿（沿用 R9，R10 无新逻辑） |
| 提交 | 见 git log |

---

## 3 R11 计划

1. 观察层计数回流（哪个服务被调最多）→ 决定第一个语义化服务；
2. `engine/systemservice` 建立"服务 → 实现类"细表，对齐 GBox `p000` 文件粒度；
3. 打开 ActivityThread 托管开关（需真机）。

---

## 4 小结

结构对齐之外，R10 做的是"**让对齐结果可见**"：覆盖率不再只存在于文档与单测里，
而是设置页能直接读到的运行期状态。
