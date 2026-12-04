# 第二十四部分 native 规则分组、角标与快捷方式

> 时间：2026-12-04
> 目标：收掉上一轮留下的隐患（多实例同进程时 native IO 规则互相覆盖），
> 并补齐两项"看起来小、但用户天天碰到"的体验：桌面角标、桌面快捷方式。

---

## 1 native IO 规则：从"进程一张表"到"按包名分组"

### 1.1 原来的问题

`nativeSetRules(...)` 的实现是 **清空全局表再填**：

```cpp
std::lock_guard<std::mutex> lock(g_mutex);
g_pkg = p;
g_rules.clear();          // ← 问题在这里
```

一个进程里跑两个应用时，第二个应用下发规则会把第一个的规则**全部抹掉**，
表现是"A 应用突然读到了自己的真实路径 / 或读到了 B 的目录"。

### 1.2 改法

```cpp
std::map<std::string, std::vector<Rule>> g_rules_by_pkg;  // 包名 → 规则组
std::vector<Rule> g_rules;                                // 扁平查找表（按前缀长度降序）
```

- 新增 JNI `nativeAddRule(pkg, guestPath, hostPath)`：只动**该包**的规则组，重复前缀幂等覆盖；
- 新增 JNI `nativeClearRules(pkg)`：只清该包（重装/换目录时用）；
- 每次变更后 `rebuild_locked()` 重建扁平表，并按 guest 前缀长度**降序**排序，
  保证最长前缀优先命中（`/data/user/0/com.foo` 不会被 `/data/data/com.foo` 之类误抢）。

Kotlin 侧把"有哪些前缀"抽成纯逻辑 `GuestPathRules`：

| 输入 | 生成的规则 |
|---|---|
| `/data/data/<pkg>` | `/data/data/<pkg>`、`/data/user/0/<pkg>`、`/data/user_de/0/<pkg>` → 同一个 host 目录 |
| `…/Android/data/<pkg>` | 该前缀本身，外加 `…/Android/obb/<pkg>` → `<host>/obb`、`…/Android/media/<pkg>` → `<host>/media` |

`NativeIo.applyRules` 现在的顺序是：**先 `clearRules(pkg)`，再逐条 `addRule`** —— 幂等、且不影响别的包。

### 1.3 多开仍然需要"不同进程"

同一包名的两个实例，guest 前缀**完全一样**（都是 `/data/data/com.foo`），
native 分组救不了这种歧义。所以补上进程分配规则：

```kotlin
SlotProcesses.indexForInstance(instanceId) = ((instanceId - 1) % 8) + 1
```

实例号 1..8 与进程 `:g1..:g8` 一一对应 —— 同包名的不同实例**必然**在不同进程，
与槽位取模的旧算法解耦（槽位仍用于 uid/槽记录）。不同包的应用可以共享进程，
这时各包各自的规则组互不干扰。

---

## 2 桌面角标

Android 没有"第三方应用直接设角标"的公开 API，只有两条路：

1. **通知自带数字**（`Notification.number`）：AOSP 与多数启动器（含华为桌面）会显示，
   这是唯一"正规"的来源；
2. **厂商启动器广播**：无公开文档、随版本变化，只能 best-effort。

实现：

| 位置 | 行为 |
|---|---|
| `NotificationBridge.post` | guest 通知里的 `number > 0` 就 `setNumber(...)` 透传；否则按"该应用当前通知数"计 |
| `BadgePusher` | 维护每个 guest 的角标数；notify 递增、cancel 递减，然后广播 |
| `BadgeTargets` | 覆盖华为（两种 action）、AOSP `BADGE_COUNT_UPDATE`、三星、小米；extras 一律用**宿主包名**（写 guest 包名桌面永远认不到） |
| 失败处理 | 每条广播独立 `try/catch`，角标失败绝不影响通知本身 |

---

## 3 桌面快捷方式

容器应用不在系统 PackageManager 里，系统不会自动生成图标，所以要自己"发布快捷方式"：

```
ShortcutPublisher.publish(app)
  ├─ Intent → SlotProcesses.componentForInstance(host, app.instanceId)
  │            + EXTRA_PACKAGE / EXTRA_COMPONENT / EXTRA_INSTANCE
  ├─ 图标：容器内的 icon.png 解码成 Bitmap（不依赖 FileProvider）
  ├─ 首选 requestPinShortcut（钉到桌面，多数国产桌面支持）
  └─ 不支持则退回 pushDynamicShortcut（长按宿主图标可见）
```

入口：应用详情页的「添加到桌面」；`ShortcutPublisher.remove()` 用于卸载时清理。

---

## 4 与 GBox 的对照

| 项 | GBox | 现在 |
|---|---|---|
| native IO 规则 | 单应用一张表（每个 App 一个进程，所以够用） | 按包名分组（支持同进程多应用） |
| 多开进程分配 | 每 App 一个 `:vlappXX` | 按实例号分配 `:gN`（1..8 一一对应） |
| 角标 | 厂商适配 | 通知 number + 厂商广播 best-effort |
| 快捷方式 | 有 | 有（钉桌面 / 长按菜单） |

---

## 5 真机验收清单

| # | 动作 | 期望 |
|---|---|---|
| 1 | 同一进程里跑两个不同应用（让它们实例号相同，例如都是 1 号） | 各自读写自己在 `data/<pkg>` 下的文件，互不串台（日志 `IO 规则下发：成功` 各一条） |
| 2 | 同一应用开两个实例并同时启动 | 两个不同 `:gN`、不同 pid；`data/<pkg>` 与 `data/<pkg>#2` 各自独立 |
| 3 | 让 guest 发 3 条通知 | 宿主通知栏有 3 条；支持的桌面显示角标 3 |
| 4 | guest 取消全部通知 | 角标归零 |
| 5 | 详情页点「添加到桌面」 | 桌面出现图标；点击进入该实例的容器页 |
| 6 | 双实例各加一个快捷方式 | 两个图标分别进各自实例 |

```powershell
adb logcat -s OpenGBoxTrace | Select-String "IO 规则下发|container page in process|notify|badge"
```

---

## 6 已知限制

1. **角标的厂商广播不保证生效**：无公开文档，桌面升级即可能失效；能保证的只有通知 `number`。
2. **快捷方式不支持自定义图标细节**（圆角/自适应图层）：直接使用容器里保存的 PNG。
3. **同进程多应用仍共用一个 native hook 集合**（映射表分组了，但 hook 是进程级的）：
   若将来出现"某应用要求进程内只有自己"的检测，需要进一步做进程独占。
4. **实例号 > 8** 会与 1 号实例复用进程 —— 但实例上限本来就是 8，暂不构成问题。

---

## 7 代码地图

| 文件 | 职责 |
|---|---|
| `core/src/main/cpp/io_redirect.cpp` | 按包名分组的规则表、`nativeAddRule`/`nativeClearRules`、最长前缀优先 |
| `runtime/GuestPathRules.kt` | 规则展开（纯逻辑） |
| `runtime/NativeIo.kt` | 下发规则（先清本包再逐条加） |
| `runtime/SlotProcesses.kt` | `indexForInstance`、`componentForInstance` |
| `runtime/BadgePusher.kt` | 角标计数 + 厂商广播；`BadgeTargets` 纯数据 |
| `runtime/NotificationBridge.kt` | 透传 `number` 并推角标 |
| `runtime/ShortcutPublisher.kt` | 快捷方式发布/移除 |
| `app/ui/detail/AppDetailSheet.kt` | 「添加到桌面」入口 |

---

## 8 小结

- **规则分组**解决了"同进程多应用互相覆盖"，**实例号分进程**解决了"同包名多实例本来就没法分"；
- **角标**以通知 `number` 为准、厂商广播兜底；**快捷方式**钉桌面或退回长按菜单；
- 上一轮文档里标的那个隐患（§4.1 "同进程多实例规则互相覆盖"）到此关闭，剩余风险只剩
  "native hook 集合仍是进程级"这一条。
