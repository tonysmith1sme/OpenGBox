# OpenGBox

在缺少 Google 服务（GMS）的 Android 设备上，以**容器**方式运行依赖 GMS 的应用，并用 **microG** 提供 GMS 兼容能力。

本仓库包含两部分：

| 目录 | 内容 |
|---|---|
| `docs/` | 对商业产品 GBox 1.8.4.02 的逆向分析与开源仿制方案（架构、机制、路线图、风险、验收） |
| `OpenGBox-app/` | **仿制工程本体**（Android，Kotlin + Jetpack Compose + Material Design 3） |

---

## 快速开始

```powershell
# 1. 准备 JDK 17 与 Android SDK（compileSdk 37 / build-tools 36）
# 2. 构建
cd OpenGBox-app
./gradlew :app:assembleDebug
```

产物：`OpenGBox-app/app/build/outputs/apk/debug/app-debug.apk`

---

## 产品目标（当前里程碑：可用）

1. **应用库**：把任意 APK 装进 OpenGBox 的“容器库”，独立于系统安装状态；
2. **启动**：从库中启动应用，交给容器运行时（`ProxyActivity` + 独立类加载器）承载；
3. **GMS 兼容**：识别并引导安装 microG（不随包分发），提供 GMS 兼容配置（版本/签名/模块应答）；
4. **UI**：Material Design 3，布局与使用习惯对齐 GBox（首页应用网格 + 侧边/底部导航 + 设置 + 详情页）。

明确的**非目标**（见 `docs/10-风险许可证与合规.md`）：不分发 Google Play 商店、不做反检测/过风控、不做静默安装、不做账号池。

---

## 工程结构

```
OpenGBox-app/
├── app/                     宿主 UI（Compose + MD3）
├── core/                    容器核心（与 UI 解耦的纯 Kotlin/Android 库）
│   ├── model/               数据模型（InstalledApp / DeviceProfile / GmsProfile）
│   ├── storage/             注册表与文件布局（users/<id>/apps.json）
│   ├── installer/           APK 解析、安装/卸载、签名与体积校验
│   ├── runtime/             启动入口、ProxyActivity、类加载器
│   └── gms/                 GMS 兼容配置与 microG 预置管理
└── docs/                    文档集（见仓库根 docs/）
```

---

## 与 GBox 的差异（摘要）

| 维度 | GBox | OpenGBox |
|---|---|---|
| 容器内核 | 闭源 vlite | 自研，Apache-2.0 |
| microG | fork 改版本号随包分发 | 官方 microG，容器层报数 |
| Play 商店 | 内置 58 MB | 不内置 |
| 商业化 | VIP/广告/埋点 | 无 |
| 隐私 | 多路上报 | 零上报 |

详细对比见 `docs/08-开源仿制总体设计.md`。

---

## 许可证

Apache License 2.0（见 `LICENSE`）。第三方组件许可见 `docs/10-风险许可证与合规.md`。
