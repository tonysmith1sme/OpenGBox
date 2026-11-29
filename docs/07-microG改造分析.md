# 07 microG 改造分析（MG / MGC）

> 对象：`MG-250952077.apk`（`com.google.android.gms`）、`MGC.apk`（`com.android.vending.mgc`）。
> 上游对照：microG GmsCore `HEAD f686900c`（2026-11-12）。
> 结论先行：**这是"外科手术式"的上游 microG 改造**——全树 17,583 个文件里只有 **4 个文件**碰宿主 ABI，但改了 3 处关键行为（版本常量、DroidGuard 云机化、Play 商店完整性短路），并新增了一个构建环境抽象 `AppEnv`。签名欺骗用的仍是**上游 microG 自带的 fake-signature 机制**，不是 GBox 发明的。

---

## 1. 基线与规模

| 项 | 值 |
|---|---|
| 基线 | microG GmsCore（Apache-2.0），`HEAD f686900c`，cronet `102.5005.125` |
| 规模 | `dex 41,482 类`、6 个 dex ≈ 51 MB |
| 模块对应 | `org/microg/gms` 子包与上游 `play-services-*` 一一对应（people 476、games 411、fido 384、auth 367、location 320、gcm 260、nearby 234、ui 184、maps 140、droidguard 121…） |
| 变体 | `play-services-location-core_gboxRelease`；资源包 `com.google.android.gms.virtual.gbox.R` |
| 版本 | `250952077` / `25.09.52 (092007-789889203)-gbox-0920` |

**改造密度**：`jadx` 全量 17,583 个文件里，只有 4 个文件出现宿主 ABI：
`AppEnv.java:78`、`ReportEvent.java:49/96`、`DroidGuardHandleImpl.java:106`、`Constants.java:11`。

---

## 2. 新增的“环境抽象”层（GBox 特有）

### 2.1 `com.google.android.gms.common.utils.AppEnv`（上游无此文件）

```java
enum ENV { gbox, single, cjy }
isGbox() / isCjy() / isVirtual()
getHostAppPackageName()   // com.gbox.android 或 com.easy.abroad
```

含义：**同一份 microG 构建被多个宿主复用**（`com.gbox.android` 与 `com.easy.abroad`），环境靠 `AppEnv` 判定。这解释了为什么 `GXX_PACKAGE_NAME` 只有一处写死、而 `ReportEvent` 用运行期 `hostAppPackageName`。

### 2.2 `Constants` 的三处改动

| 常量 | 上游 | GBox 版 |
|---|---|---|
| `GMS_VERSION_CODE` / `MAX_REFERENCE_VERSION` | `(BuildConfig.VERSION_CODE / 1000) * 1000` | **写死 `250952000`** |
| `GXX_PACKAGE_NAME` | 无 | `"com.gbox.android"` |
| `CJY_PACKAGE_NAME` | 无 | `"com.easy.abroad"` |
| 三条签名常量（`38918a45…`/`bd3242…`/`10321b…`） | — | **与上游完全一致，未改** |

### 2.3 版本伪装是“构建期双写”，不是运行期伪造

- 清单二进制里：`25.09.52 (092007-789889203)-gbox-0920` / `250952077`（`apktool.yml`、`original/AndroidManifest.xml` 可证）；
- 代码里再写死 `250952000`（**同族、相差 77**，用于 `isGooglePlayServicesAvailable` 判定）。

任何用 `GmsCoreVersion` 判定的 SDK 都会认为“已装 25.09”。

---

## 3. 三处关键行为改造

### 3.1 DroidGuard 云机化（最大改造）

```java
// DroidGuardHandleImpl.initWithRequest()
1) 向宿主取 4 个配置：switch / jwt_token / service_url / token_exp   // HostAppConfigUtil
2) switch 且 token 有效 → 走新增的 NetworkDroidGuardHandleImpl：把请求发到 service_url，远端返回 verdict
3) 失败 → 回落 Embedded（本地实现）
日志字面量：「执行云机方案」/「执行本地方案」
```

意义：SafetyNet/Play Integrity 的 `droidguard` 判定被搬到“云机”（GBox 自己的服务器侧），从而在**没有真实 GMS** 的情况下也能拿到“通过”的 verdict。

> 这是 GBox 最“灰”的一块：它不是伪造本地结果，而是**在自家服务器上跑真实 DroidGuard 流程**。OpenGBox 不实现（见 10 §3）。

### 3.2 Play 商店完整性“专门打洞”

```java
// DroidGuardHandleImpl:168-171, 216-219
if (AppEnv.isGbox() && packageName.equals("com.android.vending")
        && flow ∈ {"play_verdict_registry", "pia_express"}) {
    initWithRequest → 返回空；snapshot() → return new byte[0];
}
```

即：**只对 Play 商店的两个 integrity flow 返回空快照**，让 Play 商店的完整性检查“无从判定”而不是“判定失败”。
这是“Play 商店能在容器里活下去”的关键一行。

### 3.3 业务化让路

| 改造 | 作用 |
|---|---|
| `McsService.gboxClearCheckIn()` | `isGbox()` 时清 GCM checkin，避免多容器共用 android-id 导致推送异常（日志 `checkin Clear for gbox:`） |
| 定位三处 `isGbox()` 分支 | 弹窗直接显示 “GBox”、跳过系统定位设置校验 |

---

## 4. 宿主 ABI（4 个文件里的 3 个调用点）

| 位置 | 行为 |
|---|---|
| `AppEnv.java:78` | `ContentResolver.call("content://com.gbox.android.check_env", "check_env", null, {who=com.google.android.gms})` → 取 `platform / channel / package_name` |
| `ReportEvent.java:96` | `call("content://" + hostAppPackageName + ".check_env", "mg_event", …)` → 事件上报宿主（宿主侧转 `analysis.c.s5.o`，`get_token_time` → `compact.k.d()`） |
| `ReportEvent.java:49` | `call("content://com.easy.abroad.check_env", "whatsapp_track_event", …)`（写死另一个宿主） |
| `DroidGuardHandleImpl.java:106` | `call("content://com.easy.abroad.check_env", …)` |

宿主侧配套（GBox 主 APK）：

```
<permission android:name="com.gbox.android.mg.checkenv" protectionLevel="signatureOrSystem"/>
<provider android:name=".provider.CheckEnvProvider"
          android:authorities="com.gbox.android.check_env"
          android:exported="false"
          android:permission="com.gbox.android.mg.checkenv"/>
```

**签名绑定**意味着：伪 GMS 必须与宿主同 key，或由容器放行该权限（容器确实放行了，见 04 §2.3 的权限分流）。

---

## 5. 签名欺骗：上游自带，不是 GBox 发明

| 项 | 事实 |
|---|---|
| 机制 | microG 上游的 `fake-signature` 模块：`FAKE_PACKAGE_SIGNATURE` 权限 + `<meta-data android:name="fake-signature">` / `other-signature` |
| 指纹库 | `AAAA*` 377 条 + `NAVI*` 108 条（与上游条目数一致） |
| 华为适配 | `com.huawei.signature.diff` 三件套（与 GBox 宿主里的 `hwDiffSignature.xml` 呼应） |
| 证书 | 值是 AOSP 测试 key（`CN=Android,O=Google Inc.`），与上游**逐字节相同** |

即：**在“microG 装成系统应用/被授予 FAKE_PACKAGE_SIGNATURE”时，签名欺骗由 microG 自己做**；在容器场景里，这套机制并不是 Play 能跑的原因（见 04 §4.2 的实测：Play 不校验 GMS 签名）。GBox 宿主层只对华为地图 SDK 做了“定向签名替换”。

---

## 6. MGC（microG Companion）

| 项 | 值/事实 |
|---|---|
| 包名 | `com.android.vending.mgc`（上游 `vending-app` 的 namespace 就是 `com.android.vending`，与真 Play 冲突，必须改名） |
| 改名位置 | 构建期 `applicationId` + 清单；dex 内 “mgc” 仅 1 次、“gbox” 0 次 |
| **面被裁剪** | 只保留 `IntegrityService` / `ExpressIntegrityService`、`SettingsProvider`、`AskPermissionActivity`、`GoogleApiActivity`、华为签名 diff；**删掉了** `InAppBillingService`、`licensing.LicensingService`、`CHECK_LICENSE`、`MarketIntentRedirect`/深链、`GrantFakeSignaturePermissionActivity`、WorkApps、`installer.*`、`SplitInstallService`、`AssetModuleService` |
| 权限改动 | `com.android.vending.BILLING` 的 `protectionLevel` 从 `instant|normal` 改为 **`instant`** |

含义：GBox 只要 MGC 充当“Play 的配套包/完整性服务端”，**不需要它提供内购**（内购交给真 Play）。
副作用：容器内应用的内购走真 Play，而真 Play 在容器里能否完成购买取决于账号与地区——这也是 GBox 内购体验差的根因之一。

---

## 7. GMS 服务面：完整保留（这是“被接受”的基础）

清单与上游 `play-services-core` 逐条对应，未被削减：

- 权限：`com.google.android.c2dm.permission.RECEIVE`(normal) / `SEND`(signature|privileged)、`com.google.android.gsf.permission.READ_GSERVICES`、`com.google.android.gtalkservice.permission.GTALK_SERVICE`、`GOOGLE_AUTH{,.cp,.local,.mail,.writely}`、`AD_ID`、`CAR_*` 等；
- authority：`com.google.android.gsf.gservices`、`com.google.settings`、`subscribedfeeds`、`com.google.android.gms.fileprovider`；
- 清单内预置开关：`checkin / gcm / droidguard / safetynet / vending_*` 全为 `true`（装机即用，不需要用户在 microG 设置里手动开）。

---

## 8. 意外发现：MG 内嵌华为 HMS + 华为地图

| 项 | 规模 |
|---|---|
| `com.huawei.hms` | 2,832 类 |
| `com.huawei.map` / `com.huawei.secure` | 131 / 165 类 |
| 原生库 | `libmap.so`（9.86 MB） |
| 资源 | `agconnect-services.json`、`hmsrootcas.bks`、`Huawei_POI_*.json` |
| 清单 | `<package android:name="com.huawei.hms"/>`、`maps:6.15.1.318` |
| 代码耦合 | `org.microg.gms.maps` 共 38 类，其中 **17 类引用 `com.huawei`** |

含义：**microG 的 Maps 模块在这份构建里被替换为“华为地图”实现**（中国大陆可用性动机：Google 地图在国内不可用，华为 Map Kit 可用）。
这是 GBox 的一个“中国特色改造”，对开源复刻的价值有限（除非目标市场是国内）。

---

## 9. 改造点清单（每条：改动 / 证据 / 复刻是否必须）

| # | 改动 | 证据 | 复刻建议 |
|---|---|---|---|
| 1 | 构建期写死版本（清单 `250952077` + 代码 `250952000`） | `apktool.yml`、`Constants.java` | 不 fork 也可：容器 PM 报数即可 |
| 2 | 新增 `AppEnv`（gbox/single/cjy） | `common/utils/AppEnv.java` | 可选 |
| 3 | DroidGuard 云机化（远端 verdict） | `DroidGuardHandleImpl.initWithRequest` + `NetworkDroidGuardHandleImpl` | **不做**（合规红线） |
| 4 | Play 商店 integrity 短路（返回空快照） | `DroidGuardHandleImpl:168-171/216-219` | 视目标：若不自带 Play，不需要 |
| 5 | 宿主环境查询 `check_env` | `AppEnv.java:78` | 可选 |
| 6 | 事件上行 `mg_event` | `ReportEvent.java:96` | **不做**（零上报原则） |
| 7 | GCM checkin 清理 | `McsService.gboxClearCheckIn()` | **必须**（等价能力） |
| 8 | 定位让路（弹窗/跳过校验） | 三处 `isGbox()` | 可选 |
| 9 | MGC 改名 | 构建期 applicationId | **必须**（若要同时装真 Play） |
| 10 | MGC 裁掉 billing/licensing | 组件缺失 + `BILLING` 权限改 `instant` | 视需求（我们希望保留 billing 兼容） |
| 11 | 内嵌华为 HMS/地图 | 类数 + `libmap.so` + `maps:6.15.1.318` | **不做**（国内特化，体积巨大） |
| 12 | 清单预置开关全 true | `play-services-core` 清单 | **建议保留**（减少用户配置） |
| 13 | 签名常量未改 / fake-signature 沿用上游 | `Constants.java` + 指纹库条目数 | 沿用上游，不自造 |

---

## 10. 对 OpenGBox 的路线建议（两种，按目标选）

### 路线 A（推荐）：不 fork，容器层适配

```
官方 microG Release APK（记录版本号）
        ▲
        │ 容器 PM 应答表：报 versionCode/versionName/FLAG_SYSTEM
        │ accounts 桥：getAuthToken
        │ （可选）checkin 清理：通过 microG 的 ContentProvider/广播触发
        └── core-gmscompat
```

优点：microG 随官方升级；我们只维护“兼容层”。缺点：无法处理 Play Integrity 类强校验（但那本来就是非目标）。

### 路线 B：fork（只在需要“Play 商店 + 完整性通过”时）

按上游打 9 个补丁（来自本次分析的可复现序列）：

1. `Constants`：写死 `GMS_VERSION_CODE`（可选）；
2. 加 `AppEnv`（宿主环境抽象）；
3. 加 `HostAppConfigUtil` + DroidGuard 远端分支（⚠️ 合规敏感）；
4. Play 商店 integrity 短路（⚠️ 合规敏感）；
5. `mg_event` 上行（❌ 我们不做）；
6. checkin/定位让路；
7. vending 改名 + 裁剪；
8. 同 key 签名 + `FAKE_PACKAGE_SIGNATURE` 授权；
9. 清单预置开关（c2dm/gcm/droidguard/safetynet/vending 全 true）。

> 除 6/3/4 外，其余都可作为“兼容性补丁”接受。是否走 B 取决于产品是否必须内置 Play 商店。

---

## 11. 未解之谜

1. `AppEnv` 用 `com.gbox.android.check_env`，但 `DroidGuard`/`ReportEvent` 写死 `com.easy.abroad.check_env`——是“同厂产品共用构建的脏代码”，还是 vlite 对 authority 做了别名重写，未验证。
2. `NetworkDroidGuardHandleImpl` 的远端协议（端点/请求体/TLS pinning）未展开，仅知吃 `service_url + jwt_token`。
3. `HostApiServiceProvider` 的 AIDL 方法表未展开（只确认清单与 authority）。
4. 华为 HMS 的确切用途（顶 Maps 还是兼顶 GCM/风控）：证据到“包声明 + maps 模块版本 + 17/38 类引用”，未取证调用链。
5. 未做 41,482 类 vs 上游的逐类 diff（只做了“宿主 ABI 字符串”与“模块结构”两个尺度的对照）。

---

## 12. 证据索引

| 结论 | 证据 |
|---|---|
| 版本/包名 | `aapt dump badging MG-250952077.apk`、`apktool-mg/apktool.yml`、`original/AndroidManifest.xml` |
| 宿主 ABI | `.analysis/jadx-mg/sources/com/google/android/gms/common/utils/AppEnv.java:78`；`org/microg/gms/utils/ReportEvent.java:49,96`；`org/microg/gms/droidguard/core/DroidGuardHandleImpl.java:106,168-171,216-219`；`org/microg/gms/common/Constants.java:11` |
| checkin 清理 | `org/microg/gms/gcm/McsService.java:141,183` |
| MGC 裁剪 | `apktool-mgc/AndroidManifest.xml`（组件缺失 + `BILLING` `instant`） |
| 华为 HMS | `MG` dex 类统计、`libmap.so`、`agconnect-services.json`、清单 `<package com.huawei.hms>` |
| 上游对照 | `.analysis/upstream/GmsCore/`（HEAD `f686900c`） |
| 全量字符串 | `.analysis/raw/mg_gbox_strings.txt`（13 条命中） |
