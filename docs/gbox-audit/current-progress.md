# OpenGBox 容器工作交接

本文汇总容器工作进展和复测方法，基线为 44df111。

## 当前可以确认的范围

- 对照样本为 GBox 1.8.4.02。按主 APK 和四个内嵌 APK 分开建立 [DEX 与清单统计](apk-components.json)。[反编译说明](decompilation.md)记录 236 处 JADX 方法缺口与相应的 Smali 位置，其中 213 处有 SIMPLE 输出，23 处仅有 FALLBACK 表示。恢复代码结构后仍要逐条验证语义。
- 文件索引包括 1,021 个容器 SDK 文件、1,299 个宿主文件和 86 个 Helper 文件。[SDK 清单](source-inventory.json)里 161 个文件标记为已审查且仍有未决项，其中 126 个文件有单独笔记，另有 35 个仅有历史状态。服务端 27 个 Binder 接口的 320 个声明已经与 Smali 双向匹配，见[服务统计](binder-summary.json)。详情见[宿主与预置包适配](app-compatibility.md)。本机 APK 和反编译代码不进入提交。
- 运行环境为 `127.0.0.1:5555` 的 Android 15 模拟器，API 35、x86_64、用户 0。调试应用为 `com.tony.opengbox`。游戏到达 Start game，小红书到达登录选择页，Play 打开搜索结果并显示小红书已安装。进入页面不能验证登录、支付、游戏存档、推送或商店下载安装。
- 当前实现独立复现已确认的 Android 容器行为。尚无完整等价性的证据。自动化使用自有探针和临时签名的无代码分包，实际应用另作只读组件检查和启动观察。

## 已实现的主要流程

| 入口 | 实现与检查点 | 可追溯提交 |
| --- | --- | --- |
| [安装与更新](guest-installation.md) | 会话写入、提交封存、证书校验、原子替换和回滚。主包与功能分包共同提供组件，增删后原 PackageManager 可见新值 | `2399871`、`f8037e6`、`8a6f536`、`8e2d881`、`f5fcee3` |
| [进程与服务](service-instance-routing.md) | 用户、实例、进程名分配持久槽位。绑定按连接释放，跨实例独立调度，系统任务回到正确私有服务 | `c0ee504`、`73dc38d`、`82cef39`、`4c94fed` |
| [页面和回调](guest-callbacks.md) | 清单匹配、别名、页面栈、结果、重建、广播与服务回调。创建进程退出后再发送三类令牌 | `918e182`、`cef9014`、`362f199`、`be0e3c2` |
| [应用与存储](guest-apps.md) | 减少重复解析 APK，分离数据库、偏好、语言和网页数据，测试多进程合并偏好与 WebView 重启 | `22fb6b3`、`f5e9e78`、`b3cec60`、`0d4bb27`、`780b163` |
| [通知与应用适配](app-compatibility.md) | 聊天回复、清除回调、群聊摘要、进度、渠道与标签。商店只预热必要依赖，按清单区分后台接收器 | `568e31f`、`bfc8fbb`、`c7d42d8` |

## 后续变更

- `0e81ca2` 和 `c79f86e` 补充了按进程、UID 和 Intent 查询 Provider，以及不指定包名时的四类组件查询。容器和设备中有同名包时采用当前容器分包。保留系统已有默认项，仅当系统无处理者且发起应用是唯一匹配方时自动打开本应用页面。
- `c1d0a65`、`1cb0ecc` 和 `fc18882` 引入跨覆盖更新保持稳定的安装标识。卸载重装后旧回调不能投给新分身，旧任务会被撤销，过期的调度器不能改变新安装的任务。详见安装、回调和实例路由三份分项记录。
- `3150aaa`、`3e0c15e` 和 `f0a8b3a` 补充了分享选择页、三款实包的 19 项检查和分身范围内的通知批量撤销。实包清单查询结果见[应用适配](app-compatibility.md)。

- `b21fa45` 验证单图和多图分享、内容读取以及授权撤销。仅转交当前可读的临时授权。`dda9421` 和 `a4c58f7` 将 Android 14 起的批量取消闹钟限定到发起方的安装实例。
- `3765da6`、`2349ef3` 和 `8c511f1` 收紧宿主中继和跨包调用的可用范围，增加独立签名临时应用。`9e80531` 解决缓存进程冻结时卸载超时。`9229691` 让声明了独立进程的 Provider 在自身进程处理调用和查询，见[跨应用组件](peer-components.md)。

## 设备回归记录

北京时间 2026-12-18 深夜，在 `780b163` 对应的构建上核心 379 项、模拟器 116 项全部通过。设备回归包含四项 WebView 测试，详细条件见[网页渲染与多进程](guest-apps.md)。功能分包和真实应用的检查另计。

## 复测方法

在仓库根目录用 PowerShell 执行。设备脚本会更新调试宿主、测试 APK 和自有容器探针。分包脚本使用本次创建的随机包名，最后移除自己的测试包。避免和手工使用同一宿主的操作并行。

```powershell
adb connect 127.0.0.1:5555
adb -s 127.0.0.1:5555 get-state
.\tools\verify_guest_callbacks.ps1 -Serial 127.0.0.1:5555
.\tools\verify_guest_peers.ps1 -Serial 127.0.0.1:5555
.\tools\verify_split_installs.ps1 -Serial 127.0.0.1:5555
.\tools\verify_guest_apps.ps1 -Serial 127.0.0.1:5555
py tools/audit/index_apks.py --check
node tools/audit/index_binder_contracts.cjs --check
node tools/audit/index_app_sources.cjs --check
node tools/audit/index_jadx_gaps.cjs --check --recovered
node tools/audit/index_jadx_gaps.cjs --app --check --recovered
```

构建产物位于 `OpenGBox-app/app/build/outputs/apk/debug/app-debug.apk`。使用 `git -c core.commitGraph=false log --oneline 44df111..HEAD` 查看全部接续提交。构建输出与原始审查材料保存在本机，源码仓库中保留复测脚本、索引和结论。

## 仍需验证

优先核对整机重启后的任务、后台长时调度、跨包受限组件在动态授权变化后的行为。应用侧还需真实 ARM64 设备、其他系统版本、不同 WebView 版本，以及获得相应授权后的账户和下载流程。对未测试的 Chrome、YouTube、WhatsApp、地图和厂商系统，静态引用只用于确定测试方向。
