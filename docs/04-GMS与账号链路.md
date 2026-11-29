# 04 GMS · 账号 · 认证链路

> 本文回答一个问题：**在没有 Google 服务的手机上，容器内的应用为什么能“看见”GMS、为什么能登录 Google 账号、Play 商店为什么会工作。**
> 结论：靠四层伪造 + 一套自建账号服务。
> 关键新证据：本篇把 `com.vlite.sdk.gms.a` 的加密常量表**完整解出来了**（见 §2.2）。

---

## 1. 三件套在容器里的“身份”

| 包名 | 实体 | 作用 |
|---|---|---|
| `com.google.android.gms` | microG 改造版（`25.09.52…-gbox-0920`，vc `250952077`） | 提供 GMS 的 Binder 服务 + Google 账号 authenticator |
| `com.android.vending.mgc` | microG Companion 改造版（`40.2.48-gbox-0708`，vc `84024869`） | microG 的设置/自检 UI，独立包名避免与 Play 冲突 |
| `com.android.vending` | 真 Play 商店（`40.0.13`，vc `84001300`） | 浏览/购买/评价/自动更新 |
| `com.gbox.android.helper` | GBox 伴生壳 | 账号选择器、文件选择、内置浏览器 |

安装顺序与完整性策略见 06 §4：先 GMS，再 helper / Play；装 GMS 后会清 `com.google.android.gms.appid.xml` 与 `appid-no-backup`（防止 device id 串号）。

---

## 2. `com.vlite.sdk.gms`：GMS 专用桥

整个包只有 13 个类，分两部分：

```
gms/
├── a.java            常量与白/黑名单（字符串加密）
└── proxy/
    ├── a.java        Binder 代理基类：getBase() / isCallerScoped()
    ├── b.java        身份改写代理（uid/pid 注入）
    ├── c..k.java     11 个专用代理（各自持有加密的接口描述符 + transaction 常量）
```

### 2.1 身份改写（最核心的一招）

```java
// gms/proxy/b.java
public boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
    long saved = Binder.clearCallingIdentity();
    try {
        Binder.restoreCallingIdentity(getIdentity(Process.myUid(), Process.myPid())); // uid<<32 | pid
        return this.a.transact(code, data, reply, flags);      // 转到真正的 GMS binder
    } finally {
        Binder.restoreCallingIdentity(saved);
    }
}
public static long getIdentity(int uid, int pid) { return ((long) uid) << 32 | pid; }
```

**为什么必须这么做**：容器内应用调 GMS 的 Binder 时，GMS 侧拿到的 `Binder.getCallingUid()` 是**宿主进程的 uid**，microG 用它反查包名 → 查到 `com.gbox.android` → 判定“不是合法调用方”而拒绝。改写后，调用的“来源身份”变成容器分配的虚拟 uid/pid，microG 反查即可得到虚拟包名。

`g/java` 文档里 `getInterfaceDescriptor()` 返回的字符串也是加密的（`a(String,int,char,String,String,Object[])` 那套四元密钥解码器），说明 **11 个代理分别对应 11 个 GMS 内部 Binder 接口**，其中 `h` 的常量 `e = 47` 提示该接口有 47 个 transaction。

> 复刻要点：这一层是“GMS 能不能用”的分水岭。没有身份改写，microG 会把容器内应用当成宿主，账号/授权全挂。

### 2.2 常量表已解密（`gms/a.java`）

`gms/a.java` 的静态块用 `m[off+i] ^ (i * n) ^ key` 生成常量（`n = 859565151797114390`，`m` 是 1078 字符的表）。
我按“结果必须是包名/权限名”的约束把整张表还原了，得到 **34 条唯一字符串**：

**A. Google 生态包（“哪些包算 Google 家族”）**

```
com.google.android.gms            com.android.vending
com.google.android.gsf            com.android.vending.mgc
com.google.android.gsf.login      com.google.android.play.games
com.google.android.backup         com.google.android.backuptransport
com.google.android.feedback       com.google.android.partnersetup
com.google.android.setupwizard    com.google.android.onetimeinitializer
com.google.android.configupdater  com.google.android.syncadapters.calendar
com.google.android.syncadapters.contacts
com.google.android.apps.tachyon   com.google.android.apps.translate
com.google.android.wearable.app   com.google.android.wearable.app.cn
com.google.ar.core
```

**B. 敏感权限（决定“容器内授予 / 拒绝”）**

```
android.permission.READ_SMS              android.permission.SEND_SMS
android.permission.RECEIVE_SMS           android.permission.RECEIVE_MMS
android.permission.RECEIVE_WAP_PUSH      android.permission.READ_CELL_BROADCASTS
android.permission.READ_CALL_LOG         android.permission.WRITE_CALL_LOG
android.permission.PROCESS_OUTGOING_CALLS
android.permission.GET_ACCOUNTS
android.permission.DELETE_PACKAGES
android.permission.READ_RUNTIME_PROFILES
android.permission.MANAGE_EXTERNAL_STORAGE
android.permission.OBSERVE_GRANT_REVOKE_PERMISSIONS
```

交叉验证（宿主 Manifest）：`READ_SMS / SEND_SMS / RECEIVE_SMS / RECEIVE_MMS / READ_CALL_LOG / PROCESS_OUTGOING_CALLS / GET_ACCOUNTS / DELETE_PACKAGES` 等**确实声明在宿主**；而 `WRITE_CALL_LOG / MANAGE_EXTERNAL_STORAGE / OBSERVE_GRANT_REVOKE_PERMISSIONS` **没有声明** → 说明这张表同时用于“**能授予的**”和“**必须拒绝的**”两类权限判定。

这解释了 GBox 权限模型的关键设计：**权限不是容器自己说了算，而是宿主先声明 + 容器再按表伪造授予结果**（宿主没声明的，容器必须报“拒绝”，否则应用一用就崩）。

### 2.3 五个集合的精确语义（已定位到判定点）

对静态块做 smali 级求值后可确定每个集合的成员与用途（`l`=3、`c`=6、`d`=12、`j`=6、`k`=14）：

| 集合 | 成员 | 用途与判定点 |
|---|---|---|
| `l`（3） | `{com.android.vending, com.google.android.gms, com.google.android.gsf}` | “**是不是 GMS 三件套**”；`d(String)` = `l.contains(...)` |
| `c`（6） | `{com.android.vending, com.google.android.play.games, com.google.android.wearable.app, com.google.android.wearable.app.cn, com.google.ar.core, com.google.android.apps.tachyon}` | “**会反查 GMS 的 Google 客户端**”（这些包需要看到 GMS 存在/可用） |
| `d`（12） | `{gms, gsf, gsf.login, backuptransport, backup, configupdater, syncadapters.contacts, feedback, onetimeinitializer, partnersetup, setupwizard, syncadapters.calendar}` | “**microG 用来冒充的全家桶**”（都是 GMS 生态内的系统包） |
| `j`（6） | `SEND_SMS / READ_SMS / RECEIVE_SMS / RECEIVE_MMS / RECEIVE_WAP_PUSH / WRITE_CALL_LOG` | “**短信族权限**”：命中则**转问真机**（`this.h.checkPermission()`），即真的去要系统权限 |
| `k`（14） | `DELETE_PACKAGES / READ_RUNTIME_PROFILES / OBSERVE_GRANT_REVOKE_PERMISSIONS / GET_ACCOUNTS / READ_CELL_BROADCASTS / READ_CALL_LOG / WRITE_CALL_LOG / PROCESS_OUTGOING_CALLS / MANAGE_EXTERNAL_STORAGE` + 5 个短信族 | “**危险权限**”：命中则**直接 return 0（伪造已授予）**，除非该包在 `this.k` 有显式拒绝记录 |

`f()` = `c ∪ d`，即“按 GMS 生态对待”的总白名单（jadx 反编译失败，smali 里是 `c.contains || d.contains`），全树 21 个调用点。

**唯一权限分流点**：`server/virtualservice/permission/b.java:186-245` 的 `checkPermission`——

```java
if (j.contains(perm))  return this.h.checkPermission(perm, pkg, userId);   // 短信族：问真机
if (k.contains(perm))  return this.k.hasDenied(pkg, perm) ? -1 : 0;         // 危险权限：伪造授予
if (ACCOUNT_MANAGER.equals(perm) || RECEIVE_BOOT_COMPLETED.equals(perm)) return 0;  // 无条件放行
if (perm.startsWith("android.permission.INTERACT_ACROSS_USERS")) return -1;
// 例外：com.facebook.katana 不给伪造危险权限（否则 FB 直接崩）
```

这就是“容器内 App 申请权限为什么不弹系统框”的全部答案：**容器自己实现了一个 IPermissionChecker**，按上面的表决定“真问 / 假授 / 拒绝”。

---

## 3. 账号链路

### 3.1 三条路径

```
① 容器内应用 → AccountManager.getAuthToken(com.google)
      → vlite 虚拟 AccountManager 服务（server/virtualservice/accounts/*）
      → 宿主 com.gbox.android.components.h（extends vlite accounts 的 IAccountManager 代理，62 个方法）
      → 真实 IAccountManager（宿主进程视角）
      → microG 的 authenticator（com.google.android.gms 内的 AuthService）
      → HTTPS → accounts.google.com

② 容器内 Play 商店的“添加账号”UI
      → com.vlite.sdk.proxy.ChooseTypeAndAccountActivity / ChooseAccountTypeActivity / GPAddAccountActivity
      → 宿主 CustomAuthenticationService（AbstractAccountAuthenticator）
      → 同上

③ 容器内应用需要“选哪个账号 / 选哪个文件 / 开网页”
      → com.gbox.android.helper 的 CredentialSelectorActivity（Android Slices 渲染凭据项）
      / IntentActivity（GET_CONTENT）/ BrowserActivity（http/https）
```

### 3.2 关键类

| 类 | 角色 |
|---|---|
| `com.vlite.sdk.server.virtualservice.accounts.m` | **虚拟 `IAccountManager`** 的实现（`addAccount` / `getAuthToken` / `invalidateAuthToken`…），内含 **12 小时 token 缓存**（`43200000` ms） |
| `com.vlite.sdk.server.virtualservice.accounts.h.b` / `...accounts.b` | 虚拟账号服务基类/接口 |
| `com.gbox.android.components.h` | 宿主实现：**62 个 public 方法**，每个都转发给真实 `IAccountManager T`，把回调包成内部类 `h.b`（`IAccountManagerResponse.Stub`） |
| `com.gbox.android.components.CustomAuthenticationService` | 宿主 `Service`，托管 `AbstractAccountAuthenticator`，实现 `addAccount/getAuthToken/updateCredentials/confirmCredentials/getAuthTokenLabel/hasFeatures/features` |
| `com.gbox.android.components.WhatsAppAuthenticationService` | 同上，给 WhatsApp 专门适配（`com.whatsapp` 账号类型） |
| `com.vlite.sdk.proxy.GPAddAccountActivity` | 容器自实现的“添加账号”页：**硬编码 accountType `"com.google"`**，直接调 `accounts.m.getDefault().addAccount(...)` |
| `com.vlite.sdk.proxy.ChooseTypeAndAccountActivity` / `ChooseAccountTypeActivity` | 账号类型/账号选择页（替代系统与 GMS 界面） |
| `com.vlite.sdk.gms.proxy.*` | 账号相关的 Binder 身份改写（见 §2.1） |
| `helper/…/credentials/CredentialSelectorActivity` + `SliceData` | 容器内的凭据选择 UI（Android Slices 渲染） |

### 3.3 token 类型与用途

| 常量 | 值 | 用途 |
|---|---|---|
| `GOOGLE_ACCOUNT_TYPE` | `com.google` | 账号类型 |
| `GOOGLE_PLAY_AUTH_TOKEN_TYPE` | `oauth2:https://www.googleapis.com/auth/googleplay` | **下载管线取 token**（见 05 §2.2） |
| `GOOGLE_PLAY_CERT` | 常量 | Play 证书指纹（用于合法性判断） |

---

## 4. 签名与版本伪装

### 4.1 版本号：不是运行期伪造，而是“内置 APK 自己的 versionCode”

`250952077`（GMS）与 `84024869`（MGC）**写在 `assets/preset_app_versions.json`**，随 APK 安装进容器；在 `com.gbox` 的 Java 代码里搜这两个数字 **0 命中**。
即：microG 是**重新构建**时装上了假 `versionCode/versionName`（`-gbox-0920` / `-gbox-0708` 是改造者标记），不是运行期 hook 改的。

这解释了为什么 microG fork 的 Java 代码里找不到任何 "gbox" 字样——**改造发生在构建参数层，而不是代码层**。

### 4.2 签名：两套机制并存，但都不是“全局伪造”

**（1）microG 侧：上游自带的 fake-signature 机制。**
microG 有 `FAKE_PACKAGE_SIGNATURE` 权限 + `fake-signature`/`other-signature` 元数据 + `AAAA*`(377 条)/`NAVI*`(108 条) 指纹库 + 华为 `com.huawei.signature.diff` 三件套，证书值是 AOSP 测试 key（`CN=Android,O=Google Inc.`）。这套是**上游行为**，与 GBox 无关（详见 07 §5）。

**（2）宿主侧：按调用栈定向替换。**（`components/a0.java:1736-1755`）

```java
// 只有当调用栈里出现华为地图 SDK 的 MapClientIdentify.cregisterIdentity / registerIdentity 时，
// 才把 PackageInfo.signatures 替换成 utils/p.GOOGLE_PLAY_CERT（Google 官方证书，硬编码于 p.java:24）
if (stackContains("com.huawei.hms.maps.MapClientIdentify.cregisterIdentity")) {
    packageInfo.signatures = GOOGLE_PLAY_CERT;
}
```

含义：
1. **Play 商店并不真的校验 GMS 签名**（否则 GBox 必须全局伪造）；
2. 只有个别第三方 SDK（这里是华为地图）会做“GMS 是否官方签名”的比对，才需要点名兜底；
3. 全局伪造签名会带来兼容性/风控风险，GBox 选择不做。

> 对复刻的启示：**签名伪造应做成“按包 + 按调用方”的白名单策略**，默认关闭，遇到具体 SDK 再开——这比“全局返回 Google 证书”稳得多。

### 4.3 GMS 三件套被伪装成“系统应用”

`server/virtualservice/pm/y.java:1268-1291`：

```java
if (gms.a.d(pkg)) {                    // 命中 l（三件套）
    flags = (flags & ~FLAG_SYSTEM) | FLAG_SYSTEM;   // 强制置 FLAG_SYSTEM
}
```

很多第三方 SDK 用 `(applicationInfo.flags & FLAG_SYSTEM) != 0` 判断“GMS 是不是系统级”，这一行把答案变成“是”。

### 4.4 宿主真机环境的判断

`GBoxMarketEnvChecker`（44 KB）用两个哈希常量判断宿主是否真的装了 GMS / Play：

```java
GMS_PACKAGE_HASH = "E5182720425068E41BAA77AAA36485E3B044813F5F1B9B2F0CAEA14BF75AAA12";
GP_PACKAGE_HASH  = "6BC560052007DFB4486F378DB708538F170F77123C84987201F47CC30D994169";
```

配合 `installToHost`（把 GMS 装到宿主而非容器）、鸿蒙签名白名单（`hwDiffSignature.xml`）、`hw_sc.anco.enable` 属性判断，决定“用宿主的 GMS”还是“用容器内的 microG”。

### 4.5 包可见性分流

`context/e.java:76` 的 `f(pkg)` 是“容器内某个包要不要被注入/冒充”的总闸：

```
GMS 生态（c∪d）        → 不注入（由 microG 冒充）
com.google.* / Chrome  → 不注入
com.android.*          → 注入
其余                    → 注入
```

即：**容器内所有 `com.google.*` 一律交给 microG，绝不让真包出现**，这是避免“两个 GMS 打架”的关键。

---

## 5. 宿主与 microG 的私有握手

`CheckEnvProvider`（authority `com.gbox.android.check_env`，权限 `com.gbox.android.mg.checkenv`）是 microG 与宿主的**唯一官方通道**，三重门槛：

```java
// provider/CheckEnvProvider.java
1) extras.getString("who").equals("com.google.android.gms")   // 只服务 microG
2) authority.equals(getContext().getPackageName() + ".check_env")
3) method ∈ { check_env, mg_event, check_mk }
   - check_env  → 返回 platform / channel / package_name
   - mg_event   → 转发埋点（含 get_token_time → compact.k.d()）
   - check_mk   → 专用 HandlerThread("mg-method-handler") 排队执行
```

含义：**GBox 让 microG 能反过来问“我在谁家里跑、什么渠道、什么包名”**，用于 microG 侧的行为分支（例如是否显示 GBox 专属提示、是否上报 token 获取耗时）。

`HostApiServiceProvider`（`com.gbox.android.host_api`）则是 helper 插件的主通道：`Provider.call("connect_host_action", bundle)`，用 `host_binder_key` / `plugin_binder_key` 互换 Binder（见 06 §3.6）。

---

## 6. 复刻映射（OpenGBox）

| GBox 机制 | 我们的做法 |
|---|---|
| microG 打补丁改版本号 | **不改 microG**：`core-gmscompat` 的 FakePM 应答表报版本（可配置），microG 保持官方包可升级 |
| 容器 PM 返回 Google 证书 | 同上：只返回**证书 DER 字节**供比对 |
| Binder 身份改写（`gms/proxy/*`） | 必须自研：`Binder.clearCallingIdentity()` + 虚拟 uid/pid（API 见 08 §4.2） |
| 宿主自建 IAccountManager 服务（62 方法） | 必须：先做 `getAuthToken / getAccountsByType / addAccount / invalidate` 四个最小集，再补 session 类 |
| 容器自实现账号 UI（3 个 Activity） | 简化：直接复用 microG 的登录界面（`org.microg.gms.ui`），只保留“账号选择”一个界面 |
| 敏感权限表 | 直接沿用这张表（包名 + 权限），但**以配置形式**存在，便于随系统版本调整 |
| CheckEnvProvider 握手 | 可选：我们不需要 microG 反向查询，除非要做“GBox 式诊断” |

---

## 7. 未解之谜

1. 11 个 `gms/proxy/*` 分别对应哪些 GMS Binder 接口（描述符加密，需动态 hook `getInterfaceDescriptor()` 打印）。
2. `components/h.java` 62 个方法中，哪些是“直通”、哪些做了改写（如 `getAuthToken` 的 options 是否注入 `callerUid`），未逐方法确认。
3. `GBoxMarketEnvChecker.GMS_PACKAGE_HASH` / `GP_PACKAGE_HASH` 具体是什么哈希（证书？APK？）未验证。
4. Play 商店对 GMS 签名的具体校验点（是否真的比对证书）未在 Play 侧确认，只能从“必须伪装”反推。

---

## 8. 证据索引

| 结论 | 证据 |
|---|---|
| 身份改写 | `com/vlite/sdk/gms/proxy/b.java`（`onTransact` + `getIdentity`） |
| 常量表 | `com/vlite/sdk/gms/a.java`（`b()` 密文表 + `a(char,int,int,Object[])` 解码）；解码脚本 `.analysis/scripts/decode_gms_consts.py` |
| 虚拟账号服务 | `com/vlite/sdk/server/virtualservice/accounts/**`；`com/gbox/android/components/h.java`（62 方法） |
| 账号 UI | `com/vlite/sdk/proxy/GPAddAccountActivity.java`、`ChooseTypeAndAccountActivity.java`、`ChooseAccountTypeActivity.java` |
| Authenticator | `com/gbox/android/components/CustomAuthenticationService.java`、`WhatsAppAuthenticationService.java` |
| 环境握手 | `com/gbox/android/provider/CheckEnvProvider.java`、`HostApiServiceProvider.java` |
| 版本/签名 | `assets/preset_app_versions.json`；`aapt dump badging`；`utils/GBoxMarketEnvChecker.java` |
| token 类型 | `com/gbox/android/utils/p.java:20` |
| helper 凭据 | `.analysis/jadx-helper/sources/com/gbox/android/helper/credentials/**` |
