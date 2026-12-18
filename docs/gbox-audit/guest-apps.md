# 应用启动、存储和语言

截至 2026-12-18，设备为 127.0.0.1:5555 的 Android 15，API 35，x86_64。测试保留已有用户数据。

## 真实应用

| 应用 | 观察和改动 | 验证边界 |
|---|---|---|
| 反物质维度 3.22.1 | 大量 TextView 初始化重复调用 GuestContext.getApplicationInfo，四次主线程采样中三次停留在 APK 解析。每个加载实例缓存一份 ApplicationInfo 后恢复到 Start game 页面 | 两次 adb am start -W 冷启动分别报告 16,481 ms 和 4,743 ms。属于单次观察，Activity 时间不含游戏加载全过程。尚未操作游戏、付费或云同步 |
| 小红书 9.58.0 | 保留原安装数据，验证登录页可显示手机号登录、其他登录方式和协议选项 | 未登录，未测试私信、发帖、推送及相机 |
| Google Play 40.0.13 | 商店搜索页可见，小红书显示已安装 | 未触发新的下载。暂停、重试、安装完成通知和账号流程仍需补证 |

移除了代理 Activity 每次启动时读写剪贴板、查询设备与位置、监听端口、探测无关 Provider 和持续采样资源等诊断。显式 PackageManager 查询不复用 Context 的快照，避免覆盖运行中的组件状态。

在 f8037e6 构建上复测，先停止 OpenGBox 进程，再用 `adb -s 127.0.0.1:5555 shell am start -W -n com.tony.opengbox/.ProbeActivity --es probe.launch <包名>` 启动。三次均返回 COLD。游戏 4409 毫秒，看到 Start game。小红书 8576 毫秒，看到手机号登录与其他登录方式。Play 4717 毫秒，搜索结果显示小红书已安装。这些数值来自单次 Activity 启动计时，实际界面另行核对。未点击登录、同意、安装或开始游戏。

## 应用入口与组件查询

已在容器内验证 ACTION_MAIN 先选 INFO、再选 LAUNCHER，电视独立查询 LEANBACK_LAUNCHER。应用禁用入口后继续查找可用组件。测试应用交出 Android 13 及以上的 IntentSender，外部持有者发送后打开原应用的 INFO 页面，发送方追加的参数没有进入页面。

组件索引只保留当前 PackageManager 的少量 APK 解析结果。索引区分安装时间、实例、基础包的文件标识、长度、修改时间和查询参数。每次查询单独复制目标组件与 ApplicationInfo，再应用当前启用状态。已用返回对象的字段及嵌套 Bundle 被修改的情形验证隔离。

在同一 Android 15 模拟器上运行 GuestComponentQueryTest 的六项测试，包含分包身份、入口、批量与单项查询、组件遍历。小红书优化前一次为 69.222 秒，优化后连续三次为 3.605、3.486 和 3.380 秒。《反物质维度》从一次 3.793 秒到 2.138 和 2.038 秒。上述耗时包含整组测试，不代表应用启动耗时。当前组件元数据以基础包为准，功能分包独有的组件仍待验证。

## 文件与数据库

此前 openFileInput 会访问宿主 files。现已验证游戏读取的 player.json 位于自己的容器目录。空存档返回文件不存在，验证没有创建存档。既有用户 0 的旧目录优先级保留。无法判断归属的宿主文件不做猜测迁移。

测试覆盖单文件读写、追加、列举、删除、外部目录、SQLite 及副本隔离。真实应用发现两种绝对路径用法，分别是 AndroidX WorkManager 的 no_backup 数据库和商店后台打开的多级 cache 数据库。现在验证路径各段和规范路径，限制在本实例的私有数据子目录，旧版重复嵌套在 databases 下的现有 SQLite 文件和日志文件保留原位。直接启动商店及通过小红书拉起后台商店进程均已复测。框架存储接口不会提供独立内核 UID 的安全边界。不能据此推断所有 SharedPreferences、原生 I/O 和直接启动场景都已隔离。

## 应用语言

- GBox 的 context/f.java 用包名保存有序语言列表，context/systemservice/n.java 负责语言服务读写。p000/o2.java 的 h、k、l 调整资源，e、g 和 j 对 Chrome 有单独分支。client/hook/service/app/InstrumentationLiteApp.java 在 95–149 行处理 YouTube 设置页，166–175 行在 Chrome 设置页退出时重新应用配置。
- OpenGBox 在应用详情中提供单独的语言列表，可输入 `zh-Hant-TW,en-US`，清空后跟随容器。设置按虚拟用户、包和实例落盘，卸载时清理。新建页面和服务读取设置，代理页收到配置变化后保留应用语言。资源只影响当前实例，避免修改进程全局 Locale。
- 测试服务从临时副本实际回传有序语言列表，并核对宿主和原实例不变。暂未验证 Chrome 与 YouTube 实包、系统 LocaleManager 写回、进程默认 Locale 和完整旋转重建流程。
