# R37：Play 安装点击的真实阻断点

本轮在已登录 Play 40.0.13 中实际打开小红书详情并点击安装。通过 JDWP 在 `mgu.a(Throwable)` 捕获失败参数，读取异常类型及消息，不读取账号密码、令牌或网络请求内容。

## 已修复并在设备逐步验证

1. `SecurityException: MATCH_ANY_USER flag requires INTERACT_ACROSS_USERS ...`。来自系统 PackageManager 的 getPackageInfo。GmsResolver 对真实系统的查询移除 MATCH_ANY_USER，容器已安装包仍由虚拟表应答。修复后出现下一项错误，说明该阻断已通过。
2. `SecurityException: Must have USE_BIOMETRIC permission`。Play 安装前查询生物识别能力，宿主没有普通权限声明。补充 USE_BIOMETRIC / USE_FINGERPRINT 后，点击安装不再立即退回按钮。
3. Play 进程预热 microG 后，全局 SpoofRuntime.currentPackage 会变化。新增 GuestAppRuntime.processOwner 保留最先加载的 guest 身份，供宿主包名回退时使用。该方案仍不等于完整的每请求身份上下文，需要后续收敛。
4. Settings overlay 的值统一按字符串返回，query 支持 selectionArgs 中的键。设备仍观察到 device_provisioned 读取警告，因此不能将 Settings 链路记为完全通过。

## 修复后的实测进展

界面从“安装”推进到“取消 / 打开（未确认可用）”，展示“已经过 Play 保护机制验证”。Finsky 日志出现：

- Creating PackageInstaller Session for Package:com.xingin.xhs
- Session successfully created
- Scheduling install request ... status=SCHEDULED
- Creating job 1 ... PROVISIONING_STATE=PROVISIONED

这不是安装成功。容器 apps.json 尚无 com.xingin.xhs。

## 当前明确阻断

实际调度异常：

```
IllegalArgumentException: Tried to schedule job for non-existent component:
com.android.vending/com.google.android.finsky.scheduler.process.mainimpl.PhoneskyJobServiceMain
```

该请求仍走真实 IJobScheduler，而 guest 的 JobService 没有安装到系统。现有 JobSchedulerBridge 只替换 ServiceManager 缓存，并未可靠替换 JobSchedulerImpl 已持有的接口；且其自身逻辑只返回成功，不执行任务。两者均需解决，单纯补缓存不能验收。

安装会话仍来自宿主 PackageInstaller，观察到 USE_INSTALLER_V2 权限异常。不能通过申请系统特权解决，也不能把宿主安装会话的创建当作容器安装。

## GBox 对照与下一步

GBox 的 `server/virtualservice/job/a.java` 克隆 JobInfo，将 jobId/uid/目标组件写入元数据并映射到代理服务；`job/f.java` 提交宿主调度器；`ProxyJobService` / `job/e.java` 转发 guest 启停与 IJobCallback。需要在本项目实现完整同义链路，包括 namespace、cancel/query、JobWorkItem、重试与重启恢复。

GBox 的 `pm/installer/f.java` 管理虚拟安装会话；`d.java` 承接 openWrite、commit、abandon，再调用虚拟 PM 安装并返回状态。本项目需要将它接到已有 AppInstaller，覆盖 base/splits 与会话回调。当前尚未实现这两个完整服务，不应宣称下载安装闭环已解决。

本轮核心单元测试与调试构建通过，修复 APK 已覆盖安装。保留真实账号及 Play 数据。临时调试端口已关闭；设备调试日志级别恢复。
