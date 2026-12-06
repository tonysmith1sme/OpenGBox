# 59 · 达成：Play Store 首页在容器里正常加载（R33）

## 结果

容器（OpenGBox）里打开 Play Store，**首页正常加载**：搜索框、为您推荐 / 热门排行榜 / 儿童 / 类别四个页签、
个性化推荐的真实应用卡片（X、Firefox、Discord…）、赞助商广告位、底部「游戏 / 应用」导航。

验证截图：`.verify/r55.png`（干净重跑，spoof 全开）、`.verify/r54.png`、`.verify/r53.png`。

```
11:19 最后一次干净重跑
account: account.getAccountsAsUser type=* → 1 个
account: getAuthToken() → 容器账号 iseevollerei@gmail.com 的已有 token
instrumentation.onCreate 身份绑定：com.google.android.finsky.activities.MainActivity application=true base=true resources=true theme=true
```

## 最后两个卡点（都是"容器自己的伪装把应用坑了"）

### 1. 账号中继装晚了一步 → Play Store 判定未登录

`AccountManager` 会把 `ServiceManager.getService("account")` 的结果**缓存在静态字段**里。
我们原来在 `ContainerBootProvider.onCreate` 里装中继，而 ContentProvider 的 `onCreate`
是在 `Application.onCreate` **之后**才被 `ActivityThread` 调用的 —— 也就是说
Play Store 的 `ClassicApplication.onCreate` 早就把真系统的 binder 抓在手里了。

于是 `getAccountsByType("com.google")` 与 `getAuthToken` 全部绕过容器，落到真系统
AccountManager（设备根本没登录 Google），Play Store 看到 0 个账号 → 进
`UnauthenticatedMainActivity`（登录引导页）。

修法：把中继放到宿主 `OpenGBoxApp.onCreate()` —— 进程里最早能跑我们自己代码的点。
另外把 `AccountServiceInjector` 的 `log` 参数接上（之前是默认 no-op，中继完全是黑盒，
连"它到底有没有被调用"都看不见）。

修完日志立刻能看到 Play Store 的真实调用序列：

```
account.getAccountsAsUser type=* → 1 个
account: getAuthToken 参数 name=iseelevollerei@gmail.com type=com.google tokenType=null 回调=true
account: getAuthToken() → 容器账号 iseelevollerei@gmail.com 的已有 token
```

### 2. 网络隔离伪造了"离线"状态 → 首页永远"请重试"

`ConnectivitySpoofer` 原本把真实的 `NetworkInfo` **重建成新对象**再回给应用
（`NetworkInfo(type, subtype, typeName, subtypeName)` + `setDetailedState`）。
重建出来的对象丢了 `mIsAvailable` 之类的内部位，跨 binder 回包后客户端拿到的连接状态
和系统本来给的**不是同一个东西**：Play Store 判定"没网"，首页停在

```
请重试 / 等待时玩玩这些游戏
```

而设备其实完全连得上 —— 宿主自检（`--es probe.http x`，同一台设备、同一进程模型）：

```
https://play-fe.googleapis.com/fdfe/selfUpdate → HTTP 400（353 ms）
https://play.googleapis.com/play/log/timestamp → HTTP 200（199 ms）
```

修法：**只抹身份线索，不碰在线状态**。改成原地把 `NetworkInfo.mExtraInfo`（SSID）置空，
其余字段一律沿用系统真实值。改完 spoof 打开也能正常加载首页。

## 顺带修的一个隐患

`net_guard.cpp` 的 `connect` 代理：PLT 改写拿不到原函数指针时 `orig_connect` 是 null，
老写法直接 `return -1` —— 那等于**每一条 TCP 连接都失败**。改成
PLT → `dlsym(RTLD_NEXT)` → `syscall(__NR_connect)` 三级兜底。

## 整条链路（现在的形态，对应 GBox）

```
Launcher / Probe
  → ContainerRuntime.launch          选槽位、起组件桩 ComponentProxyStubs$ActivityNN
  → 系统 ActivityThread 造 Activity
      InstrumentationProxy.newActivity   桩类 → guest 真实类（guest ClassLoader）
      InstrumentationProxy.onCreate      绑 mApplication / mBase / mResources / Theme
  → GuestAppRuntime.build            存储隔离、DexClassLoader、Resources、uid、native IO
  → ContainerEngine.installObserveTaps（宿主 Application.onCreate 里）
      账号中继、Settings 替身、Connectivity/WiFi/位置/运营商伪装、AMS/ATMS 代理
  → guest Application.onCreate → providers → MainActivity
  → account.getAccountsAsUser / getAuthToken  由容器应答
  → Cronet 发 play.googleapis.com 请求（网络状态用真实值）
  → 首页渲染
```

任务列表里这个 Play Store 是**它自己的一个窗口**（`affinity=com.tony.opengbox.win.g1`），
与 OpenGBox 本体分开 —— 与 GBox 的后台观感一致。

## 仍待打磨（不影响首页）

- `getRunningTasks` / `getAppTasks` 尚未按 guest 包名伪造。
- 容器内 `com.google.android.gms.microg.settings` 的读取早期会失败一次
  （provider 尚未就绪），Play Store 会缓存一次失败结果。
- `Looper: Thread identity changed ...` 在 houdini 翻译线程上偶发，属噪音。
