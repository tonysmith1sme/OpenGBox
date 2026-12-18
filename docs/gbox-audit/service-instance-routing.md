# 服务、分身和后台任务

2026-12-18，Android 15 模拟器。原先仅按包名选实例的问题已在服务协议、进程分配、任务转发和测试中逐步处理。下表描述 OpenGBox 的实现。GBox 的代码依据另见[容器回调](guest-callbacks.md)及[源码审查清单](source-inventory.json)。

| 环节 | 已实现 | 复核入口 |
| --- | --- | --- |
| 持久化进程分配 | 分配表在独立锁下读写，用同目录文件原子替换。默认用户保留旧键。其他用户和独立进程名进入不同键 | `InstalledApp.processKey`、`ProcessSlotPersistenceTest` |
| 跨进程请求 | Binder 协议第 6 版写入目标用户、实例、包、类、绑定令牌、进程名和有类型的 Intent。拒绝未知版本。目标身份从协议字段读取 | `CrossProcProtocol.Request`、`CrossProcClient.ServiceRequest`、`CrossProcIntentContractTest` |
| 代理与服务创建 | 代理和进程端复查当前用户、登记实例和进程槽位。指定实例丢失时拒绝调用，避免跳到主实例 | `ContainerBrokerService`、`ProcessAgent`、`GuestServiceHost` |
| 绑定和解绑 | 绑定、监听死亡、取消监听和解绑共用连接令牌。按 Intent 过滤条件区分绑定组，最后一个连接离开时处理解绑或后续重绑 | `GuestServiceBindingTest` |
| 后台任务 | 按用户、实例、包、命名空间和应用任务号映射系统任务。单独封装路由元数据，保留应用自己的 extras。还原应用任务号、组件和命名空间 | `GuestJobScheduler`、`JobScope`、`JobRoutingExtras`、`ContainerJobService` |
| 系统回调 | 任务完成和工作项应答使用系统任务号转发。应用侧看到原任务号。异步完成前保留连接，避免重复应答 | `JobCallbackContractTest`、`GuestJobExecutionTest` |

## 实测

- 分配表从旧偏好文件迁移后，模拟器上原有 9 个分配保持一致。另有并发读写测试。
- 对同一测试包创建临时分身。主实例与分身分别返回不同的 Binder 和私有数据目录。两个普通连接中仅最后一次解绑触发释放，异组绑定和重绑单独断言。
- 两实例使用相同任务号 19472。在一次实测中映射为 100409 和 100410。取消分身任务后，主实例仍可查询。重排后分别通过 Android JobScheduler 强制执行，核对各自的文件标记和完成状态。映射号由运行时分配。
- 单独运行异步结束与两个排队工作项的用例。验证命名空间、队列内容和完成顺序。每次测试只删除自己创建的临时分身、工作标记与任务。

## 仍需验证

当前每个引擎使用启动时选定用户的登记表。完整的在线跨用户切换、进程被杀后重连、系统重启后任务重投、多个同包实例同时停止前台服务和长期后台耗电还需单独验证。进程内部分表仍依赖槽位独占约束。尚未用 Android 16 及以上的真实调度器跑同样的测试。
