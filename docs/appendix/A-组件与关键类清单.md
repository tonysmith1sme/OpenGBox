# 附录 A 组件清单与关键类角色

> 完整清单见同目录 **`A-组件清单.csv`**（1378 条：activity 909 / service 325 / provider 125 / receiver 19，字段：type,name,process,exported,authorities,permission）。本文件只列“需要理解的角色”。

---

## A.1 规模统计

| 类型 | 总数 | 其中容器 Stub | 其中业务/第三方 | 导出 |
|---|---|---|---|---|
| activity | 909 | 800 | 109 | 17 |
| service | 325 | 500（Service/Foreground/Telecom 各 100 + 200 业务/第三方） | 25 | 12 |
| provider | 125 | 100 | 25 | 4 |
| receiver | 19 | 0 | 19 | 8 |

> 注：service 的 325 = 100(Service) + 100(ForegroundService) + 100(TelecomService) + 25(业务)。导出组件共 **41** 个，是攻击面审计的重点（见 A.5）。

---

## A.2 容器（vlite）关键组件

| 组件 | 类型 | 作用 |
|---|---|---|
| `com.vlite.sdk.server.ServerProvider` | provider | 容器**服务端入口**（authority `com.gbox.android.vlite.provider`），客户端通过它拿 Server 的 Binder |
| `com.vlite.sdk.server.proxy.ContentProviderProxy` | provider | 虚拟 App 的 ContentProvider 统一代理（`com.gbox.android.cp_proxy`） |
| `com.vlite.sdk.server.proxy.ContentProviderResourceProxy` | provider | 资源型 Provider 代理（`com.gbox.android.cp_resource`），给虚拟 App 提供资源访问 |
| `ComponentProxyStubs$Activity01..64` × 8 形态 | activity | 虚拟 Activity 的宿主壳（普通/竖屏/横屏/PIP/PIP竖/PIP横/对话框/对话框横） |
| `ComponentProxyStubs$Service01..64` / `ForegroundService..` / `TelecomService..` | service | 虚拟 Service / 前台 Service / 电信服务 |
| `ComponentProxyStubs$ContentProvider01..64` | provider | 虚拟 Provider 的占位 |
| `com.vlite.sdk.proxy.StubService` | service(基类) | 虚拟 Service 的宿主壳基类，内部维护 `Map<String, Binder>` 与虚拟服务注册表 |
| `PendingActivityProxyStub` / `PendingServiceProxyStub` / `PendingReceiverProxyStub` | activity/service/receiver | PendingIntent 虚拟化（把虚拟 App 的 PendingIntent 换成宿主的） |
| `com.vlite.sdk.proxy.NotificationServiceStub` | service | 通知监听（`BIND_NOTIFICATION_LISTENER_SERVICE`），用于容器内通知管理 |
| `com.vlite.sdk.proxy.IntentChooserActivity` | activity | 容器内“选择器”（分享/打开方式） |
| `com.vlite.sdk.proxy.RequestPermissionsActivity` | activity | 容器内权限申请代跑 |
| `com.vlite.sdk.proxy.ShortcutForwardActivity` | activity | 快捷方式跳转中转（桌面快捷方式 → 虚拟 App） |
| `com.vlite.sdk.proxy.ChooseTypeAndAccountActivity` / `ChooseAccountTypeActivity` / `GPAddAccountActivity` | activity | **账号选择/添加账户 UI**（容器自己实现，替代系统/GMS 的账户界面） |
| `com.vlite.sdk.server.virtualservice.job.ProxyJobService` / `JobServiceProxyStub` | service | JobScheduler 虚拟化 |
| `com.vlite.sdk.extension.vpn.ProxyVpnService` | service | **声明但空实现**（150 字节），预留的按应用 VPN 能力，本版本未启用 |
| `com.vlite.sdk.proxy.ResolverActivity` | activity | 解析器（隐式 Intent 选择） |

---

## A.3 宿主（GBox）关键组件

| 组件 | 类型 | 作用 |
|---|---|---|
| `SplashActivity` | activity | 启动页；初始化容器、检查预置包 |
| `MainActivity` | activity | 主界面（应用列表） |
| `LaunchAppActivity` | activity(导出) | 启动容器内应用（供外部/快捷方式调用） |
| `ShortcutLaunchAppActivity` | activity(导出) | 桌面快捷方式入口 |
| `CloneActivity` | activity | 克隆/多开 |
| `AppInstallerActivity` / `InstallAppDialogActivity` | activity | APK 安装（容器内） |
| `MicroGForceInstallActivity` | activity | 强制安装/修复 microG |
| `GpErrorDialogActivity` / `UnableStartGmsGooglePlayDetailsActivity` | activity | Play/GMS 异常兜底提示 |
| `RegionActivity` / `DeviceBrandChooseActivity` | activity | 地区、机型选择（影响容器内 Build/CountryIso） |
| `SettingsActivity` / `AdvancedSettingActivity` / `AppSettingsActivity` / `PermissionSettingsActivity` | activity | 设置体系 |
| `GoogleAccountManagerActivity` | activity | Google 账号管理入口 |
| `WebActivity` / `Enterprise*WebActivity` / `XWebActivity` | activity | 内置浏览器壳（拦截 `accounts.google.com`、`auth_token=` 等） |
| `DeeplinkActivity` / `GoogleMapDynamicLinkActivity` | activity(导出) | 深链 |
| `PendingIntentProxyActivity` | activity(导出) | PendingIntent 代理 |
| `com.gbox.android.components.CustomAuthenticationService` | service(导出) | **自建 AccountManager 服务**（`AbstractAccountAuthenticator` 实现） |
| `com.gbox.android.components.WhatsAppAuthenticationService` | service(导出) | WhatsApp 专用账号认证适配 |
| `WhatsAppContactsSyncAdapterService` | service(导出) | WhatsApp 通讯录同步适配 |
| `CustomAccountReceiver` | receiver(导出) | 账号变更广播 |
| `BootCompletedReceiver` | receiver(导出) | 开机自启 |
| `com.gbox.android.provider.CheckEnvProvider` | provider | 供 microG 检查“是否运行在 GBox 内”（权限 `com.gbox.android.mg.checkenv`） |
| `com.gbox.android.provider.HostApiServiceProvider` | provider | 宿主 API 通道（`com.gbox.android.host_api`） |
| `com.gbox.android.provider.UpdateInfoContentProvider` | provider(导出) | 更新信息（authority 含 `updateinfo`/`updateappinfo`） |
| `com.gbox.android.listeners.GPContentProvider` | provider | Play 相关数据通道 |
| `ShortcutService` | service | 快捷方式管理 |
| `DownloadContentProvider` | provider | 下载中心数据（`com.gbox.android.download.api`） |
| `CustomEventProvider` / `CustomEventMainProcessProvider` | provider | 跨进程事件总线 |

---

## A.4 第三方 SDK 带入的组件（可裁剪）

| 来源 | 组件 |
|---|---|
| 华为 HMS Push / AGC | `HmsMsgService`、`PushMsgReceiver`、`PushReceiver`、`PushProvider` |
| 华为广告（PPS） | `PPSLauncherActivity`、`PPSECProvider` |
| 华为 DTM（动态标签） | `PreviewActivity`、`VisualActivity` |
| AndroidX WorkManager | `SystemJobService`、`DiagnosticsReceiver` |
| AndroidX ProfileInstaller | `ProfileInstallReceiver` |
| 小图/图库（PictureSelector） | `PictureSelectorSupporterActivity` 等 |
| Bugly / xCrash | 无组件（仅 so） |

复刻时这些**全部不要**，体积可从 118 MB 降到 10 MB 级。

---

## A.5 导出组件（攻击面）清单

41 个导出组件里，需要重点审计的：

| 组件 | 风险 |
|---|---|
| `LaunchAppActivity`、`ShortcutLaunchAppActivity` | 任意应用可拉起容器内应用（越权启动） |
| `UpdateInfoContentProvider` | 导出 Provider，需校验调用方 |
| `CustomAuthenticationService`、`WhatsAppAuthenticationService` | 导出账号服务，可能被第三方伪造请求 |
| `PendingActivityProxyStub`、`PendingServiceProxyStub`、`PendingReceiverProxyStub` | PendingIntent 代理，需防伪造 |
| `ServerProvider`、`ContentProviderProxy`、`ContentProviderResourceProxy` | 容器核心通道，必须做权限校验 |
| `ProxyVpnService` | `BIND_VPN_SERVICE`，虽空实现也应移除或加权限 |
| 华为推送/广告组件 | 第三方 SDK，建议整体移除 |

---

## A.6 关键类角色速查（容器）

| 类 | 角色 |
|---|---|
| `com.vlite.sdk.a` | 对外门面实现（532 行），几乎所有 API 转发到 `p000.*` / `server.*` / `client.*` |
| `com.vlite.sdk.i` | SDK 初始化与配置入口（`context.i.m()` 用来判断“当前是否在容器子进程”） |
| `com.vlite.sdk.c` / `g` | 门面接口与其抽象实现 |
| `com.vlite.sdk.application.InstrumentationProxy` | `Instrumentation` 全量委托包装（生命周期总闸） |
| `com.vlite.sdk.servicehook.a` | 动态代理 Hook 基类（`d()` 前置、`g()` 后置、`h` 结果容器） |
| `com.vlite.sdk.context.i` | 容器 Context（主线程 Handler、当前进程判断、全局 Context） |
| `com.vlite.sdk.jni.Native` | native 方法声明（IO/属性/地址拦截） |
| `com.vlite.sdk.gms.a` | GMS 白名单/常量（字符串加密） |
| `com.vlite.sdk.gms.proxy.a` | Binder 代理基类（`getBase()`、`isCallerScoped()`） |
| `com.vlite.sdk.gms.proxy.b` | 身份改写代理（`Binder.clearCallingIdentity/restoreCallingIdentity`） |
| `com.vlite.sdk.proxy.i` | 所有 Activity Stub 的基类（`onCreate` → compat 检查 → 可能 `finishAndRemoveTask`） |
| `com.vlite.sdk.proxy.StubService` | 虚拟 Service 基类，内部 `Map<String,b>` 与 `b.a(Binder,String)` 注册表 |
| `com.vlite.sdk.compat.LiteCompatibility` | ROM/版本兼容开关（行为降级） |
