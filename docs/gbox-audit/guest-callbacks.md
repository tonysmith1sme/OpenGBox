# 容器回调与服务生命周期验证

2026-12-18，GBox 1.8.4.02，Android 15 / API 35，x86_64 模拟器。

## 从源码到实现

| GBox 入口 | 观察到的行为 | OpenGBox 改动 |
| --- | --- | --- |
| `context/systemservice/f.java` 的 A–G、I、M、g、y 与 `utils/f.java:d` | 根据 sender 类型选择组件。每个 Intent 分别解析 MIME，原类型、目标与原始 Intent 可还原 | 只替换原调用的 Intent 数组。保留 resolvedTypes 的索引和 null 值。类型 1 进入广播，2 进入页面，4 和 5 进入槽位服务。3 留给系统 |
| `p000/l1.java:a` 与三个 `proxy/Pending*ProxyStub` | 分离原始参数与发送时参数，再转交虚拟组件 | 使用带类型的 Intent 保存原始载荷。保留创建者已有参数，合入系统实际送达的新值。按创建者、用户、实例和目标区分令牌 |
| `client/k.java:3144–3172` | 创建接收器，挂接 PendingResult，使用受限 Context，检查是否转交异步完成权 | 64 个非导出接收器与对应服务、页面同进程。显式组件使用目标应用工厂和类加载器。同步结束与 goAsync 分开处理 |
| `proxy/StubService.java:618–675,791–875,940–960` | 创建与绑定、启动分别执行，转交前设置类加载器。辅助方法 n 的 JADX 缺口在 smali_classes4 对应文件第 1648 行起可查，为 Binder 构造器选择 | 启动服务不调用 onBind。绑定建立后，服务端按连接令牌精确释放。前台转交使用宿主短时通知 |
| `client/virtualservice/g.java:118–192` | filterEquals 分组，组内共享 Binder，最后解绑时记录 onUnbind 返回值 | 每个服务独立维护绑定组。同组共享，异组分离。申请重绑后再次连接触发 onRebind。保留本地 Play 后台端点的延迟销毁策略 |

## 实测与边界

使用 `tools/verify_guest_callbacks.ps1` 构建和安装调试版本、导入 Probe Guest、核对容器内 APK 的 SHA-256，再执行设备回归。需要 Android 用户 0、已配置的 SDK、JDK 和可用的 adb。脚本更新同名探针和宿主，保留现有应用数据。`-SkipBuild` 只用于复核刚刚构建的 APK。

- 初始化阶段曾递归预热商店伴侣包并导致令牌请求超时。普通应用现在按需解析跨包 Provider，Play 只预热 GMS 与 GSF。应用完成 attach 后可由同一初始化线程复用，失败时回滚缓存。
- 直接广播、包内隐式广播、异步 goAsync、可变与不可变令牌、普通和前台服务以及真实 Activity 的保存与恢复已跑通。重建时自定义 Parcelable 由应用类加载器恢复，生命周期顺序单独断言。
- 包内查询覆盖动作、分类、MIME、scheme、主机、路径、别名、启用状态、导出限制及 Android 13 的类型化参数。功能分包独有的四类组件也已单独测试。无指定包名的多应用查询仍需按组件类型分别核对。
- 服务分身、JobScheduler 命名空间、异步完成和队列处理见[实例路由](service-instance-routing.md)。安装回调及中断恢复见[安装过程](guest-installation.md)。

## 页面与进程退出

- 对照 `p000/a5.java:54–84`、`p000/t3.java:592–625` 和 `proxy/IntentChooserActivity.java`，分别检查页面路由、结果令牌和多 Intent 的顺序。OpenGBox 为直接打开页面和 PendingIntent 页面栈保留原始载荷。测试覆盖隐式页面、别名、首次填入分类、一次性令牌、返回结果、重建及用户取消。自定义 Parcelable 和 ClipData 用发起方的类加载器恢复。
- 临时副本创建页面、服务和广播三类令牌，测试进程持有它们。等待创建者的 Binder 死亡后再发送，核对新 PID 以及原副本的私有目录。此项验证应用进程退出，未覆盖整机重启。
- 安装回调、通知操作和网页渲染都通过应用自己的真实 Android 接口触发。分组结果与限制见[接续说明](current-progress.md)。

待验证项包括跨包受权限保护的组件、长时间前台任务、商店实际下载进度和登录流程。身份分类字段与 GBox 的 MIME 拼接表示不同。
