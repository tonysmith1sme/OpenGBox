# 附录 B 配置与数据格式

> 目的：给出“可实现的契约”。GBox 原有的文件名/字段仅作参照，我们用自己的 schema，但保持**向后兼容的读取能力**。

---

## B.1 预置应用清单（沿用 GBox 的格式，已验证可用）

`assets/preset_app_versions.json`（真实样本，节选）：

```json
{
  "com.android.vending.mgc": {
    "version_name": "40.2.48-gbox-0708",
    "size": 3468804,
    "sha256": "0914021aaeb27ca254fe8dff7bae791568f82009ebd5ffce286b3e4abd19e111",
    "version_code": 84024869,
    "asset_path": "preset_apps/MGC.apk"
  },
  "com.gbox.android.helper": {
    "version_name": "1.0.23",
    "size": 7012673,
    "sha256": "8dc144008507189ff36b88a25fc9b067f5c832edba3e9e50c8e663e4ec9323d4",
    "version_code": 123,
    "asset_path": "preset_apps/gbox-helper.apk"
  },
  "com.android.vending": {
    "version_name": "40.0.13-23 [0] [PR] 612537281",
    "size": 61718181,
    "sha256": "c56dedb39391b25ab35b25d8045300f0147582026a74d2d8f1e581b2cebcb88a",
    "version_code": 84001300,
    "asset_path": "preset_apps/gpstore400013.apk"
  },
  "com.google.android.gms": {
    "version_name": "25.09.52 (092007-789889203)-gbox-0920",
    "size": 39732061,
    "sha256": "ff7bffc4af468cd0e706f72da632be2bff4dab9689b08f8ef53b0e302e0c721a",
    "version_code": 250952077,
    "asset_path": "preset_apps/MG-250952077.apk"
  }
}
```

**OpenGBox 版本**（新增字段用 `+` 标注）：

```json
{
  "schema": 2,
  "packages": {
    "com.google.android.gms": {
      "kind": "gms",
      "source": { "type": "url", "url": "https://github.com/microg/GmsCore/releases/download/vX.Y.Z/…apk" },
      "version_name": "…",
      "version_code": 0.0,
      "size": 0,
      "sha256": "…",
      "signer_sha256": "…",
      "required": true,
      "auto_install": true
    }
  }
}
```

校验顺序：`size → sha256 → APK 签名指纹（signer_sha256） → minSdk ≤ 设备`。任一失败即中止并要求用户手动安装。

---

## B.2 容器安装登记（`users/<id>/apps.json`）

```json
{
  "schema": 1,
  "userId": 0,
  "apps": {
    "com.example.app": {
      "packageName": "com.example.app",
      "versionName": "1.2.3",
      "versionCode": 123,
      "virtualUid": 10023,
      "slot": 3,
      "abi": "arm64-v8a",
      "targetSdk": 34,
      "minSdk": 26,
      "label": "Example",
      "icon": "icons/com.example.app.png",
      "installedAt": 1764300000000,
      "updatedAt": 1764300000000,
      "source": "store|local|preset",
      "splits": ["base.apk", "split_config.arm64_v8a.apk"],
      "signatures": ["AB:CD:…"],
      "flags": { "debuggable": false, "system": false, "cloned": false },
      "permissions": { "granted": ["android.permission.CAMERA"], "denied": [] },
      "launchComponent": "com.example.app/.MainActivity",
      "disabled": false
    }
  }
}
```

写入策略：先写 `apps.json.tmp` → `fsync` → `rename`（防截断损坏；GBox 商业版更新日志里 744/749 条正是这类问题）。

---

## B.3 设备信息模板（`users/<id>/profile.json`）

```json
{
  "schema": 1,
  "id": "pixel8",
  "label": "Pixel 8 (Android 14)",
  "build": {
    "BRAND": "google", "MANUFACTURER": "Google", "MODEL": "Pixel 8",
    "DEVICE": "shiba", "PRODUCT": "shiba", "BOARD": "shiba",
    "HARDWARE": "shiba", "FINGERPRINT": "google/shiba/shiba:14/UQ1A.240205.004/11269751:user/release-keys",
    "ID": "UQ1A.240205.004", "TAGS": "release-keys", "TYPE": "user",
    "DISPLAY": "UQ1A.240205.004", "BOOTLOADER": "ripcurrent-14.1-11269751",
    "SOC_MANUFACTURER": "Google", "SOC_MODEL": "Tensor G3"
  },
  "properties": {
    "ro.product.model": "Pixel 8",
    "ro.product.brand": "google",
    "ro.build.version.sdk": "34",
    "ro.build.version.release": "14",
    "ro.build.version.security_patch": "2024-02-05",
    "ro.opengles.version": "196610",
    "ro.sf.lcd_density": "420",
    "ro.product.cpu.abilist": "arm64-v8a,armeabi-v7a,armeabi"
  },
  "display": { "widthPx": 1080, "heightPx": 2400, "densityDpi": 420 },
  "locale": { "language": "en", "country": "US", "timezone": "America/Los_Angeles" },
  "network": { "operatorAlpha": "T-Mobile", "mcc": "310", "mnc": "260", "countryIso": "US" }
}
```

一致性要求（否则会引发检测）：`Build.MODEL` 必须与 `ro.product.model` 一致；`SDK/RELEASE` 与容器实际运行版本不能矛盾；`abilist` 必须包含设备真实 ABI。

---

## B.4 GMS 兼容策略（`gms-profile.json`，可热更新但只从本地读取）

```json
{
  "schema": 1,
  "gms": {
    "package": "com.google.android.gms",
    "reportedVersionCode": 250952077,
    "reportedVersionName": "25.09.52 (092007-789889203)",
    "signatureDerBase64": "MIIEQzCCAqugAwIBAgIJA…",
    "signatureSha256": "…",
    "modules": ["auth", "games", "location", "gcm", "maps", "cast", "wallet", "nearby", "phenotype", "droidguard"],
    "serviceActions": [
      "com.google.android.gms.common.service.START",
      "com.google.android.gms.auth.api.signin.service.START",
      "com.google.android.gms.games.service.START",
      "com.google.android.gms.location.internal.LocationService",
      "com.google.android.c2dm.intent.REGISTER"
    ]
  },
  "vending": {
    "package": "com.android.vending",
    "reportedVersionCode": 84001300,
    "signatureSha256": "…"
  },
  "playStoreChecks": {
    "fakeSignatureForGms": true,
    "fakeSignatureForVending": true,
    "relaxVersionCheck": true
  }
}
```

约束：

- `signatureDerBase64` 只用于**返回证书字节**给调用方比对，不涉及私钥，不用于签名任何东西。
- `relaxVersionCheck` 仅影响“我们自己的应答表”，不修改任何第三方 APK。
- 该文件不得从网络下发（防止被投毒），只随版本发布。

---

## B.5 槽位与进程映射（`users/<id>/slots.json`）

```json
{
  "schema": 1,
  "slots": {
    "1": { "userId": 0, "pkg": "com.google.android.gms", "pid": 12345, "startedAt": 1764300000000 },
    "3": { "userId": 0, "pkg": "com.example.app", "pid": 12350, "startedAt": 1764300005000 }
  },
  "capacity": 64
}
```

规则：

- 槽位号 = 进程名后缀（十六进制，`01`..`40`），一个槽位同一时刻只服务一个 `(userId, pkg)`。
- 进程退出 → 槽位置空，但 `app.slot` 保留作为“偏好槽位”（下次启动复用，减少冷启动开销）。
- 槽位耗尽 → 按 LRU 杀进程回收；连续失败 3 次 → 上报本地事件。

---

## B.6 权限策略（`users/<id>/permissions.json`）

```json
{
  "schema": 1,
  "policy": {
    "com.example.app": {
      "default": "ask",
      "granted": ["android.permission.CAMERA"],
      "denied": ["android.permission.READ_CONTACTS"],
      "autoGrant": ["android.permission.INTERNET", "android.permission.VIBRATE"]
    }
  },
  "sensitive": [
    "android.permission.READ_SMS", "android.permission.READ_CALL_LOG",
    "android.permission.ACCESS_FINE_LOCATION", "android.permission.READ_CONTACTS"
  ]
}
```

约定：`sensitive` 列表中的权限**永不自动授予**，必须在容器 UI 里由用户显式确认（这也是与“恶意软件载体”划清界限的设计）。

---

## B.7 日志与诊断包（`files/logs/`）

```
logs/
├── container-2026-11-29.log      # 容器内核日志（滚动，7 天）
├── crash/<pkg>-<ts>.txt          # 崩溃栈（xCrash 产出）
└── diag-<ts>.zip                 # 用户手动导出的诊断包
```

诊断包内容：设备信息（脱敏 IMEI/序列号）、容器配置、应用清单（仅包名/版本）、最近 200 行日志、崩溃栈。**不含**：账号、token、聊天内容、文件内容、剪贴板。
