# OpenGBox

OpenGBox 是一个无需 Root 的 Android 应用容器。你可以在容器里运行应用，为同一应用创建多个分身，分别保存数据和设置语言。设备缺少 Google 服务时，还可以在容器里安装 microG。

[下载最新正式版](https://github.com/tonysmith1sme/OpenGBox/releases/latest) · [所有版本与校验文件](https://github.com/tonysmith1sme/OpenGBox/releases) · [更新日志](CHANGELOG.md)

## 开始使用

需要 Android 8.0 或更高版本。在发布页选择文件名以 `-signed.apk` 结尾的正式包。

> 遇到 Google 服务框架组件冲突时，请保留系统服务并更新 OpenGBox。[0.1.5](https://github.com/tonysmith1sme/OpenGBox/releases/tag/v0.1.5) 包含 Play 商店启动修复，HarmonyOS 4.2 和卓易通的实际运行结果[仍待确认](docs/反编译进度与待办.md#华为安装问题)。

1. **添加应用**　点首页右下角的「＋」选择 APK、APKS、XAPK 或 APKM 文件。也可以点顶部的手机图标，选择「从本机添加」。
2. **打开应用**　点应用图标，在详情页选择「打开」。需要第二份独立数据时，点「多开」。
3. **设置语言**　在分身详情页点「应用语言」，按优先顺序输入语言代码（如 `zh-CN,en-US`），点「保存」。重新打开的页面会使用应用支持的语言。

正式包不含 microG 或 Google Play 商店。需要 microG 时，进入「设置 → microG 组件」下载安装，或选择本地 APK。首次引导中的商店安装可以跳过。

此前的设备验证主要使用 Android 15 x86_64 模拟器。账号登录、商店下载安装、支付和长期推送仍需实测。详见[兼容性记录](docs/gbox-audit/app-compatibility.md)。

## 从源码构建

准备 JDK 17、Android SDK 37、NDK `28.1.13356709` 和 CMake `3.22.1`。在仓库根目录执行以下命令。Windows PowerShell 用户将 `./gradlew` 换成 `.\gradlew.bat`。

```sh
cd OpenGBox-app
./gradlew :core:testDebugUnitTest :app:assembleDebug
```

调试包位于 `OpenGBox-app/app/build/outputs/apk/debug/app-debug.apk`。调试包与正式包的签名不同，无法互相覆盖安装。

## 开发资料

- [反编译进度与待办](docs/反编译进度与待办.md) · [容器实现与设备复测](docs/gbox-audit/current-progress.md) · [历史设计文档](docs/README.md)
- [CI 构建](.github/workflows/ci.yml) · [本地签名脚本（PowerShell）](tools/sign-release.ps1) · [本地签名脚本（Bash）](tools/sign-release.sh)

OpenGBox 采用 [Apache-2.0](LICENSE) 许可。GBox 仅用于行为对照，原始 APK 和反编译源码不随仓库分发。项目使用 Jetpack Compose 和 [ShadowHook](OpenGBox-app/core/src/main/cpp/third_party/bhook/LICENSE)，可选安装 [microG](https://github.com/microg/GmsCore)。
