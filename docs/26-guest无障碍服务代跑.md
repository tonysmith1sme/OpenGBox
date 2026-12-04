# 第二十六部分 让 guest 自己的无障碍服务跑起来

> 时间：2026-12-04
> 上一轮留下的最后一条"量级不同"的缺口：guest 应用自己声明的 `AccessibilityService`
> 在容器里拿不到系统绑定。本轮把它接上 —— 用**宿主代跑**的方式。

---

## 1 为什么只能"代跑"

Android 绑定无障碍服务的三个硬前提：

1. 服务在**已安装应用**的 manifest 里声明，且带 `android.permission.BIND_ACCESSIBILITY_SERVICE`；
2. 系统 `AccessibilityManagerService` 能通过 PackageManager 解析到它；
3. 用户在系统设置里启用（写入 `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES`）。

容器里的应用**不在 PackageManager 里**（这正是容器的定义），第 2 条永远不成立。
所以只有一条路：**宿主自己注册一个无障碍服务**，拿到系统事件后再转发给
容器内被实例化的 guest `AccessibilityService`。

```
系统 → 宿主 AccessibilityBridgeService（系统唯一认识的那个）
            │ onAccessibilityEvent(event)
            ▼
     AccessibilityRouter（进程内单例）
            │ 按每个 guest 自己声明的配置过滤
            ▼
     GuestAccessibilityHost
            └─ guest AccessibilityService.onAccessibilityEvent(copy)
```

---

## 2 实现

### 2.1 识别 guest 的无障碍服务

`AccessibilityRegistry.scan(app)`：用 `PackageManager.getPackageArchiveInfo(GET_SERVICES or GET_META_DATA)`
解析归档 APK，判据只有一条 —— `ServiceInfo.permission == BIND_ACCESSIBILITY_SERVICE`。
同时取出 `meta-data android.accessibilityservice` 的资源 id（配置所在 XML）。

### 2.2 事件过滤（纯逻辑）

`AccessibilityConfig` + `AccessibilityFilter`：

| 配置项 | 过滤规则 |
|---|---|
| `eventTypes` | 0 表示"全部"，否则按位与判断 |
| `packageNames` | 空表示全部；支持 `*`、`com.foo.*` 前缀通配、精确匹配 |

这一步很重要：一次系统事件会分发给**所有已启用**的 guest 服务，
过滤错了就是把 A 应用的事件喂给 B 应用的服务。

### 2.3 代跑 guest 服务

`GuestAccessibilityHost`：

1. 用容器已有的 `GuestAppRuntime`（同一个 ClassLoader / Application）；
2. `clazz.newInstance()` → 反射 `AccessibilityService.attach(context, ActivityThread, className, token, application, serviceInfo)`；
3. 反射调用 `onServiceConnected()`（系统会调，这里自己调）；
4. 收到事件时在主线程投递 `AccessibilityEvent.obtain(event)` 的副本（避免事件被回收）；
5. 停止时依次 `onInterrupt()` → `onUnbind()` → `onDestroy()`。

`AccessibilityRouter`：宿主 `AccessibilityBridgeService.onAccessibilityEvent` 的唯一入口；
进程内单例，首次创建时把用户在"无障碍代理"页勾选的服务拉起来。

### 2.4 宿主无障碍配置的变化（重要）

上一轮是"只做连通性验证"的保守配置：

```xml
android:canRetrieveWindowContent="false"
android:accessibilityEventTypes="typeWindowStateChanged"
```

本轮必须放宽，否则 guest 拿不到可用的内容：

```xml
android:accessibilityEventTypes="typeAllMask"
android:accessibilityFeedbackType="feedbackAllMask"
android:accessibilityFlags="flagDefault|flagRetrieveInteractiveWindows|flagReportViewIds|flagIncludeNotImportantViews"
android:canRetrieveWindowContent="true"
android:notificationTimeout="100"
```

隐私边界仍然保留：事件只在进程内转发给**用户显式勾选**的 guest 服务，
不落盘、不上传、不写日志内容。

---

## 3 能力边界（必须说清）

| 能力 | 代跑模式下 |
|---|---|
| `onAccessibilityEvent(event)` | ✅ 真实事件，来自系统 |
| `getServiceInfo()` | ✅ 来自 guest 自己的 XML 配置 |
| `onInterrupt()` / `onUnbind()` / `onDestroy()` | ✅ 由容器驱动 |
| `getRootInActiveWindow()` / `findAccessibilityNodeInfosByViewId()` | ⚠️ 返回 null —— 依赖系统侧的 `IAccessibilityServiceConnection`，代跑实例没有 |
| `performGlobalAction()` / `performAction()` | ⚠️ 返回 false —— 同上 |
| `getWindows()` | ⚠️ 空列表 |

结论：**监听类**无障碍应用（读屏提示、输入法增强、事件统计、焦点跟随）可以工作；
**操作类**（自动点击、节点遍历、跨应用自动化）在代跑模式下不可用。
这属于系统架构限制，不是"还没做完"。

要做真正的操作类代理，需要让 guest 的 AIDL 调用穿过宿主的
`IAccessibilityServiceConnection`（参数映射 + 回调代理），是另一个量级的工程。

---

## 4 真机验收清单

| # | 动作 | 期望 |
|---|---|---|
| 1 | 设置 → 无障碍代理 | 显示宿主服务状态；未启用时给出"去系统设置启用" |
| 2 | 在系统设置里启用宿主无障碍服务 | 回到页面状态变"已启用" |
| 3 | 安装一个带无障碍服务的 APK 进容器 | 列表出现该应用与其服务类名 |
| 4 | 勾选它 | 日志 `a11y guest 服务已启动：<cls>` |
| 5 | 在别的应用里滚动/点击 | guest 服务收到事件（它自己的 UI/日志可见） |
| 6 | 取消勾选 | 日志 `a11y guest 服务已停止`；不再收到事件 |
| 7 | 只勾选了包名白名单的服务 | 其它包的事件不会被投递（按配置过滤） |

```powershell
adb logcat -s OpenGBoxTrace | Select-String "a11y"
adb shell dumpsys accessibility | Select-String "opengbox"
```

---

## 5 已知限制

1. **节点查询与自动操作不可用**（见 §3），代跑模式只覆盖事件监听。
2. **guest 的 `accessibility-service` XML 暂按默认配置**：识别到了资源 id，但尚未解析
   （`eventTypes/packageNames` 目前取默认值 = 全部）。解析 XML 需要 `Resources.getXml`，
   下一步补上即可限定到文件里声明的范围。
3. **所有 guest 服务跑在宿主主进程**（`AccessibilityBridgeService` 所在进程），
   与 guest 自己的 `:gN` 进程不同；因此服务内依赖进程内单例的逻辑可能与它自己的 Activity 不一致。
4. **一个宿主服务 = 一份系统授权**：如果系统只绑定了宿主服务，那容器内所有 guest 服务
   共享同一份"系统可见性"，无法做到"每个 guest 独立授权"。

---

## 6 代码地图

| 文件 | 职责 |
|---|---|
| `access/AccessibilityRegistry.kt` | 扫描归档 APK 里的无障碍服务；`AccessibilityConfig`/`AccessibilityFilter`（纯逻辑） |
| `access/GuestAccessibilityHost.kt` | 代跑 guest 服务 + `AccessibilityRouter` + 设置存储 |
| `access/AccessibilityBridgeService.kt` | 宿主无障碍服务；事件转发入口 |
| `core/src/main/res/xml/opengbox_accessibility.xml` | 宿主无障碍配置（typeAllMask / canRetrieveWindowContent） |
| `app/ui/access/*` | "无障碍代理"页与 ViewModel |
| `app/ui/settings/SettingsScreen.kt` | 入口跳转 |

---

## 7 小结

- guest 的无障碍服务**能跑起来了**：事件真实、生命周期由容器驱动、按各自配置过滤；
- 但"操作类"能力受限于系统架构，代跑实例拿不到 service connection —— 这一条写在 §3，
  不是待办，而是边界；
- 下一步若要做到"操作类也能用"，需要 AIDL 级代理（把 guest 的
  `IAccessibilityServiceConnection` 调用映射到宿主的真实连接），工作量与一个模块相当。
