# GBox 容器全面审计与融合

从[反编译进度与待办](../反编译进度与待办.md)查看未审查目录、缺失方法和下一步目标。[容器实现与复测记录](current-progress.md)列出关键提交和测试范围。

2026-12-18 的接续工作见[应用启动、存储和语言](guest-apps.md)、[容器回调](guest-callbacks.md)、[服务和任务分身路由](service-instance-routing.md)、[容器安装与更新](guest-installation.md)和[反编译缺失方法定位](decompilation.md)。原审计记录保留当时的结论，后续变更以分项验证记录为准。

目标保持为：审查 GBox 全部容器代码，识别 App 优化与身份伪装流程，逐项融合并验证。当前未完成，不以源码扫描或编译成功代替全面验收。

## 覆盖基线

新版[宿主与预置包审阅](app-compatibility.md)补充了主应用、Helper 的源文件索引，以及 5 个 APK 的组件、DEX 和原生库清单。自动索引与人工审查进度分开计算。

source-inventory.json 记录 .analysis/jadx/sources/com/vlite/sdk 下 1021 个 Java 源文件的相对路径、SHA-256、字节数、反编译缺口标记及审查状态。该目录外的辅助 APK、原生库、资源和动态配置仍需单独建表；清单不是“全部已反编译”的证明。

## 本轮证据

| 来源 | 行为 | 当前处置 |
|---|---|---|
| context/k.java a(String) | 同步 Process.setArgV0 与 DdmHandleAppName.setAppName | 在现有进程名同步中补齐 DDM；core 单元测试及 app 构建通过，设备 DDM 行为待验证 |
| compat/LiteCompatibility.java | 按 guest targetSdk 禁用特定兼容变更，保留原系统代理 | 待完整映射 change ID 和调用时机 |
| compat/g.java p(ComponentInfo,...) | 组件显式状态优先，Facebook 默认 enabled 特例 | 待核对包状态持久化、调用方及适用版本 |
| context/e.java | 宿主系统依赖包 / 当前 WebView / Google 包分类 | 待核对包可见性与跨包 Context 创建链 |
| p000/t0.java | 两组按包名列举的名单 | 语义未确认，不直接照搬 |
| client/hook/service/app/InstrumentationLiteApp.java a(Activity) | YouTube 指定 Activity 的 locale 调整 | 待追踪 o2.f 和 locale 来源 |

## 执行顺序

1. 初始化 / Context / PackageManager / targetSdk 兼容层。
2. 服务、任务、广播、PendingIntent、安装会话和持久化。
3. 账号、GMS、WebView、资源、ABI 和原生路径。
4. 按 App 区分的规则及配置来源；区分静态默认与运行时下发。
5. 原生 JNI 导出、调用者和实现缺口，补反编译失败的方法。
6. 逐项运行验证和回归；保留无法验证与不适用项及理由。

每个实现必须记录源码依据、适用条件、OpenGBox 入口和验证范围。对混淆产生的 throw null / 伪分支必须回看 dex，不能当作业务行为移植。

### targetSdk 代理的适用性核验

LiteCompatibility.c 只有 SDK>=30 且宿主 targetSdk>=30 且 guest targetSdk<宿主时才装代理。OpenGBox 当前 targetSdk=28，不满足此入口条件，因此不能为“对齐”而无条件全局禁用这些变更。已记录此差异，未来提升宿主 targetSdk 时再启用对应策略。change ID 清单来自 LiteCompatibility 静态初始化块，仍需核对 ROM 字段取值。


## 组件与 split 资源查询融合

证据：client/hook/service/pm/a.java 的组件代理先向虚拟 PM 查询（反编译位置约 1939、2911），宿主回退受包分类限制；本项目 Activity/Receiver 查询此前始终转系统 PMS。现补齐从已登记 APK 查询 ActivityInfo/ReceiverInfo，未知 guest 组件明确 NameNotFoundException；Activity 资源读取走 guest 资源；合成 ApplicationInfo 携带 split 路径，PackageManager 资源构造加载所有 split。

验证：core:testDebugUnitTest / app:assembleDebug 通过。设备 GuestComponentQueryTest 指定 com.xingin.xhs，逐个查询清单 Activity、Receiver，核对源路径、split 数量、资源获取和不存在组件，1 test 通过（79.47 秒）。该验证未覆盖组件 enabled 状态持久化、typed ComponentInfoFlags 和 intent-filter 解析，仍待后续补齐。

专项规则核验补充：p000/o1 的 Facebook appBounds 修补要求 utils/c0.l（SDK>=36 或 SDK35 且预览条件）及 guest targetSdk>=35。不能简化成所有 Android15 场景。

## Android 13 typed 组件接口与状态存储审查

四种 ComponentInfoFlags 重载（Activity/Receiver/Service/Provider）已路由到虚拟查询，避免 PackageManager 默认实现抛 UnsupportedOperationException。扩展设备测试覆盖四类 typed 查询，在 Play 安装的 kajfosz.antimatterdimensions 上通过（1.043 秒）；构建和 core 单元测试通过。

GBox server/virtualservice/pm/e.java 的 user_component_state_<user> SharedPreferences 提供按用户组件状态持久化与按包清理，compat/g.p 优先应用覆盖状态。当前 OpenGBox 仅静态 COMPONENT_STATE Map，仍存在进程重启丢失、跨进程不共享和多实例不隔离的问题；此项明确未融合，不能宣称组件状态链完成。

## 组件状态持久化：首阶段

依据 server/virtualservice/pm/e.java 的按用户组件状态表，新增 ComponentStateStore。运行时按 userId / instanceId 分目录，以包名与类名作为键；每次读取磁盘，文件锁协调多个进程，AtomicFile 保护写入。DEFAULT 删除覆盖值，非法状态拒绝。旧构造器保留独立内存状态，避免测试或临时 PM 实例污染全局。

验证：core:testDebugUnitTest、app:assembleDebug、app:assembleDebugAndroidTest 通过；模拟器 ComponentStateStoreTest 通过，覆盖重新创建 store、用户/实例隔离、DEFAULT 恢复与 20 个并发更新。新版已覆盖安装，保留应用数据。尚未验证独立进程并发和进程重启；ComponentInfo.enabled、查询过滤、卸载清理仍未融合，不能视为完整组件状态链。

## 组件显式开关影响直接查询

依照 compat/g.p 的显式状态优先规则，Activity/Receiver/Service/Provider 直接查询应用 enabled 覆盖。解析 archive 时保留禁用组件，再按 MATCH_DISABLED_COMPONENTS / MATCH_DISABLED_UNTIL_USED_COMPONENTS 判断是否返回；Service/Provider 同步替换虚拟 ApplicationInfo。未移植 Facebook 默认强制启用特例，其适用范围仍需验证。

验证：core 单元测试及 debug/test APK 构建通过；模拟器 ComponentStateStoreTest 指定 kajfosz.antimatterdimensions，2 tests 通过，包含禁用后普通查询抛 NameNotFoundException、带 MATCH_DISABLED_COMPONENTS 返回 enabled=false、DEFAULT 恢复后可见。此测试只验证 Activity 的运行效果，其他组件和 Intent resolver、包级 enabled、卸载清理仍待扩展。

## 卸载清理组件覆盖

依据 server/virtualservice/pm/e.b.c 的 package + 分隔符前缀清理，ComponentStateStore 新增同锁事务内按包删除；AppInstaller.uninstall 在移除登记前清理对应 app.userId / instanceId 的状态。共享 ContainerPaths.componentStateDir，避免启动和卸载路径漂移。升级安装继续保留状态。

验证：core:testDebugUnitTest、debug 与 androidTest APK 构建通过；覆盖安装后 ComponentStateStoreTest 2 tests 通过，新增验证删除 example.app 的所有组件且保留 example.application 的状态。没有为验证清理而卸载真实用户应用；完整卸载/重装设备链仍待验证。

## 包 Context 与网络安全配置审查

GBox p000/s3.f 用 createPackageContext(pkg,3) 获取通知资源；client/k 也用此接口创建 Service 和加载类。OpenGBox GuestContext 原先全部委托宿主，对仅虚拟安装的自身包会 NameNotFoundException。现自身包返回当前 guest Context，保留资源和类加载器；系统/宿主包仍委托系统。其他虚拟包 Context 仍待实现，不能通过 GuestAppRuntime.get 强行初始化另一个 Application（会改变进程身份）。

新增 binary-inventory.json，覆盖当前解包目录 lib 下全部 SO 与 assets 下 APK/SO/DEX/JAR，记录长度及 SHA256，全部仍标 unreviewed。此清单不代表原生反编译完成，也不覆盖动态下载产物。

新发现：p000/r0 在 SDK>=30 且 GMS 服务时清理 ApplicationConfig.sInstance 并调用 NetworkSecurityConfigProvider.handleNewApplication；client/k.X0 在 GMS guest 的 networkSecurityConfigRes 非零时于 makeApplication 前清空旧实例。client/k 中还存在 guest/host 配置安装与回退分支（约 532–768），需回看 dex 补全后再融合。当前不能仅清空 singleton 而缺少后续安装。

上述自身包 Context 修复验证：core 单元测试、debug / androidTest 构建通过；模拟器 GuestPackageContextTest 1 test 通过，覆盖自身包两类 flags、资源/类加载器保留、android 包遵循宿主委托结果和缺失包异常。最初测试错误假定 createPackageContext("android") 的 packageName 一定为 android，设备实际遵循宿主 Context 的 framework 特例；改为比较宿主同调用的结果后通过。新版已覆盖安装。未验证跨虚拟包 Context 与 WebView 初始化。

## guest 网络安全 XML 安装

回看 apktool/smali_classes4/com/vlite/sdk/client/k.smali 的 H0：确认先读取 ApplicationConfig.sInstance、清空、调用 NetworkSecurityConfigProvider.install(guestContext)，而非只采用 JADX 注释。新增 GuestNetworkSecurity，在 guest Application 构造前、XML 资源 ID 非零时安装；反射不可用明确记录，若安装未产生配置则恢复旧实例。安装已更新 singleton 但随后抛异常时保留新配置。GmsResolver 同时复制 archive ApplicationInfo.networkSecurityConfigRes，避免合成信息丢失资源 ID。

暂未实现无 guest XML 时 GBox L0 的宿主空配置回退，也未接入 p000/r0 的 GMS Service 再初始化入口；这些仍需生命周期验证。此改动不改变证书验证策略，不额外添加信任证书。

验证结果：core:testDebugUnitTest 与 app:assembleDebug 通过，覆盖安装并启动 microG 后，engine.log 多个 guest 进程记录 Guest NetworkSecurityConfig: NoSuchFieldException。因此设备上尚未成功安装 guest 配置，不可宣称 TLS 配置切换已生效。当前失败发生在清空 singleton 前，原配置保留。需继续定位 Android15 ROM 上反射字段的可见性/名称；补充异常字段名诊断以区分 ApplicationInfo 与 ApplicationConfig。

## Android15 隐藏字段访问定位

设备已明确失败字段为 ApplicationInfo.networkSecurityConfigRes（并非证明 ROM 删除字段）。复用 InstallerTransport 的 native attached-thread 模式新增 NativeFields：GetFieldID / GetStaticFieldID + ToReflectedField 返回真实字段句柄，避免固定 ART 偏移。接入资源 ID 复制及 ApplicationConfig.sInstance 访问。仍需验证后续 install 方法是否同样受限。

NativeFields 验证：三 ABI 构建、core 单元测试通过；新 APK 覆盖安装并启动 microG，最新进程不再报 networkSecurityConfigRes 字段缺失，而推进到 NetworkSecurityConfigProvider.install(Context) 的 NoSuchMethodException。说明字段句柄链实际通过，但方法仍受隐藏 API 限制；尚未修改 singleton，原配置保留。下一步需同样为隐藏静态方法提供原生解析/调用入口，不能宣称网络配置安装完成。

## 隐藏静态方法句柄

NativeMethods 使用与 NativeFields 相同的 attached-thread JNI 路径，GetStaticMethodID + ToReflectedMethod 解析 install(Context)，然后在原调用线程 invoke，保留初始化线程语义。另核对 GBox proxy/StubService 约 644/837：在服务获取/绑定前调用 r0.b；am/f 约484 在 SDK>=30、虚拟 GMS 进程且 J(ServiceInfo) 命中时清理配置。服务入口仍待融合，不能用 Application 入口覆盖其验证范围。

验证：三 ABI、core 单元测试及 debug 构建通过；覆盖安装 microG 最新进程从 NoSuchMethodException 推进到 InvocationTargetException，证明隐藏方法已成功解析并被调用。补充区分方法抛错但 singleton 已更新（GBox H0 同样检查该状态）与 singleton 仍为空的失败；前者记录 ready，后者恢复旧配置并报告实际 cause。该最后诊断分支尚未在设备复验，不能据此判定 XML 已生效。

最新设备验证：重建并覆盖安装后，microG 日志出现 Guest NetworkSecurityConfig ready，install 抛 RuntimeException 但 singleton 非空。此证据只证明 singleton 建立，不证明 XML 惰性解析或 TLS 请求成功。新增替换前通过 guest Resources.getXml 检查资源有效性，并输出 RuntimeException 的实际 message，待下一轮安装验证。

进一步核对 am/f.J：仅命中宿主包且类名前缀为 ComponentProxyStubs 的代理 Service，不能解释为所有 GMS Service 创建都清空配置。OpenGBox 应针对代理生命周期分析，避免照抄成每个 Service 无条件清空。

设备复验通过 XML 预读，最新 microG 主/服务进程均报告 ready；实际 RuntimeException 为 Failed to install provider as highest priority provider. Provider was installed at position -1，即重复注册已存在的安全 Provider，并非字段或 XML 读取失败。此验证证明 XML 资源可访问且 ApplicationConfig 已设置，尚不证明真实 Google TLS 登录成功。后续应按 GBox r0.e 使用 handleNewApplication 做服务重建，避免重复注册 Provider；原始 H0 的 install 行为已保留且准确记录。

## GMS Service 网络配置重建

依照 p000/r0.b/c/e，SDK>=30 且 Google 三件套 Service 创建前使用 guest Context 调用 handleNewApplication；复用已有 JNI 方法解析和 singleton 失败恢复，不重复执行 install 的 Provider 注册。接入 GuestServiceHost 创建真实 Service 之前。当前只覆盖新建服务入口，已存在服务重复 bind 与系统代理创建消息清理尚未覆盖。

验证：core 单元测试和 app:assembleDebug 通过。覆盖安装并启动 microG，最新服务进程 p6725 多次记录 Guest NetworkSecurityConfig handleNewApplication ready，未出现该入口的反射失败或重复 Provider 注册异常。Application 的 install 仍按既有 GBox H0 路径报告已存在 Provider 的 -1，已建立配置保留。Google 真实登录与长期 TLS 请求未测试；重复绑定、代理 Service 生命周期仍未完成。

## 服务复用入口与审查状态

对照 GBox StubService 的 bind/start 在获取已有 Service 记录前调用 r0.b，OpenGBox ensureRunning 的复用提前返回分支现同样重建配置。新建服务仍走已有入口。core 单元测试与 debug 构建通过；新版覆盖安装。尚无专门的重复 bind/start 设备断言，不用新建服务日志代替复用验证。

source-inventory 六项更新为 reviewed-with-open-items，并逐项记录未完成范围；1015 项仍 unreviewed。状态仅表明已读及核对，不代表对应功能全部融合或运行验证。

## 多开包视图与服务身份差异

检查发现 GmsPackageState 使用 associateBy(packageName)，同包多个实例取决于登记顺序，会把自身 ApplicationInfo / 组件 APK 查询指到另一副本。现按调用方包名选择 callerInstanceId，其他包优先默认实例1，缺少默认时稳定选最小实例号；GuestAppRuntime 注入调用方身份。新增测试覆盖列表正反顺序、自身副本、跨包默认及仅有副本。

另确认 GuestServiceHost resolve 虽接收 callerInstanceId，但返回 ComponentName 后丢失实例；running key 只有包名/类名，创建时 registry.find(package) 默认实例。GBox StubService 同时校验虚拟进程名和虚拟用户。此服务多开隔离缺口尚未修复，后续必须统一路由、运行键、停止/解绑和进程分配；不能仅改创建时 find 而宣称完成。

本阶段验证：core:testDebugUnitTest（含新增实例顺序测试）及 app:assembleDebug 通过。多开实际设备运行尚未验证，服务隔离修复仍待后续。

## 批量包查询统一实例视图

单包实例选择后仍发现安装列表直接遍历 containerApps，合并时后一个副本覆盖前一个；无 package 限制的服务查询也遍历所有副本。新增 visibleApps 统一唯一包视图，安装列表复用 getPackageInfo/getApplicationInfo，保留各单包查询已有清单元数据与签名处理。服务 archive 查询使用同一视图。测试增加唯一包数量及当前副本断言。此改动不解决 GuestServiceHost 的实例路由缺口。

验证：core:testDebugUnitTest 与 app:assembleDebug 通过。当前只验证视图选择的单元行为和构建；批量 API 真机结果与服务多开端到端仍未验证。

## 批量查询设备验证

GuestComponentQueryTest 新增真实已安装包的批量/单包一致性断言：唯一包结果、ApplicationInfo.sourceDir、Activity 清单、原始签名及 split 路径。模拟器 kajfosz.antimatterdimensions 上 2 tests 通过（3.34s），新版覆盖安装。首次旧组件测试失败于默认禁用图标别名，因测试遍历 archive 全清单但未请求 MATCH_DISABLED_COMPONENTS；已为该全清单验证补标志，普通查询隐藏禁用组件仍由 ComponentStateStoreTest 单独覆盖。本测试未创建副本，不能证明多开服务或多实例设备隔离。

## compat 辅助链扩展审查

逐方法阅读 compat/a,f,h,j,k,l,m,n,o 九个文件，审查状态与缺口写入 source-inventory。关键待融合：l 的 AttributionSource 复制并保留 next 链后改 uid/package；m 的 API29 Binder WorkSource 临时作用域与 finally 恢复；n 的 JobWorkItem Intent 路由同时保留 workId/grants/deliveryCount。当前 GuestJobScheduler.enqueue 只改 JobInfo，work 原样转发，证据为明确功能缺口。k 的 StrictMode 禁用在 client/k 条件分支内调用，必须先解出条件再接入。j 为普通 Objects 兼容，不应制造无意义副本。其他方法调用者与设备验证尚待推进。

本轮仅新增审查证据，没有把九个文件标为融合完成。源码清单现15项 reviewed-with-open-items，1006项 unreviewed；原生库、helper APK 仍需独立审查。

## JobWorkItem 调用点校正与回调清理证据

校正上一节：server/virtualservice/job/f.enqueue 改写 JobInfo 后原样传 JobWorkItem；compat/n.a 实际由 job/e.dequeueWork 在系统出队之后调用。因此 GuestJobScheduler.enqueue 原样传 work 本身不构成与 GBox 的差异，不能直接增加入队包装。此前缺口判断范围过宽，以本节为准。

逐方法阅读 p000/l1：从 selector 提取原始 Intent，恢复 component/package/selector/flags/type/data，合并 ClipData、fill-in 与 base extras。compat/n 再构造 work 并复制 workId/grants/deliveryCount。OpenGBox 没有同样 selector 包装，不能直接套用 _vlite_ 字段；需先确定本项目自己的 envelope 生产者。

job/e 的 jobFinished 先转发宿主 jobId，再调用幂等 m0 解绑并从管理器移除；callbackEmpty/n0 的失败路径也清理。当前 ContainerJobService 的 active 表没有移除，jobFinished 回调只透传，空 Binder/断连调用 jobFinished 但未解绑，dispatch 失败也缺少终止清理。这是新的明确生命周期缺口。实现前需从当前设备 IJobCallback Stub 读取事务号，避免用未经验证的硬编码号处理结束回调。

本轮是调用点和失败路径审查，没有新增运行行为。增加 p000/l1、compat/b 的逐方法审查记录；job/e 与 job/f 仅审查相关方法，整文件仍保留 unreviewed。

## Job 失败与停止清理首阶段

依据 job/e 的 m0 幂等清理，ContainerJobService 为 null Binder、断连、binding died、null binding、dispatch 异常和停止新增统一清理，移除 active/binder/connection 并解绑。异步连接回调用 JobParameters 实例检查，忽略旧执行的迟到回调；onStopJob 使用当前记录清理（系统可能传新的 JobParameters 对象）。bind 立即失败返回 false 并清理；服务销毁释放残留连接。正常完成回调、重新调度策略及完整 JobWorkItem 链仍待补齐。

验证：最终版本 core:testDebugUnitTest 与 app:assembleDebug 通过。没有新增故障注入设备测试，尚未覆盖断连/重复停止/回调完成的端到端行为；本阶段不宣称任务会话完整。停止派发异常被隔离，finally 仍执行释放。

## JobParameters 回调类型修复

当前 dispatch 曾把 callback 强转 IBinder，并向 IJobCallback 字段写入裸 Binder，后续 writeToParcel 调 asBinder 会违反字段类型。现使用 NativeFields 解析 callback 的明确 JNI 签名，读取 IInterface.asBinder；写回实现 IJobCallback 的动态代理，其 asBinder 返回转发 Binder。jobId 同样使用隐藏字段解析，避免 Android15 getDeclaredField 被过滤。代理仅供 Parcelable 传输，实际 guest 回调经过 Binder；未实现本地业务方法调用。

此修复尚不包含正常完成回调清理、出队 Intent 修复或完整任务状态机；需真实 JobService 运行验证。

验证：core:testDebugUnitTest 与 app:assembleDebug 通过。回调接口的真实 JobService Parcelable/Binder 往返尚未做专项设备验证，不能将构建通过视为任务回调链通过。

## Job 回调契约设备纠正

新增 JobCallbackContractTest 读取当前 ROM 的五个 IJobCallback 事务常量并核对唯一性。第一次设备测试发现 JobParameters.callback 实际类型是 android.os.IBinder，推翻上一节“总是 IJobCallback”的判断。现写回按 Field.type 分支，IBinder 字段写裸 Binder，接口字段写 typed proxy；读取兼容两者。上一节对字段类型的泛化结论以此为准。

正常 jobFinished 事务号从运行时 Stub 常量解析，转发成功后将清理投递主线程，并由参数身份检查防止迟到完成清理新执行。若常量不可解析只保留转发，不按猜测事务号清理。尚需真实任务完成往返验证。

验证：最终 core 单元测试、debug / androidTest 构建通过；模拟器 JobCallbackContractTest 1 test 通过，当前 ROM 事务号为 jobFinished=7、ackStart=3、ackStop=4、dequeue=5、complete=6，callback 字段为 IBinder。新版已覆盖安装。该测试仅验证接口契约，不代表真实 jobFinished 清理或出队完成通过。

## 同步结束的 Job 清理

IJobCallback.acknowledgeStartMessage(jobId, ongoing=false) 表示 onStartJob 同步完成，不保证后续 jobFinished。当前桥只监听 jobFinished 会留下该类连接。现运行时解析 acknowledgeStartMessage 事务号，读取 ongoing 后恢复 Parcel 位置，成功转发 false 后也投递主线程清理。保留原始字节转发，不吞回调。同步结束的真实设备往返测试仍待补充；此前 callback 类型注释已按设备证据纠正。

验证：core:testDebugUnitTest 与 app:assembleDebug 通过。本阶段未新增设备同步 JobService 测试，不能宣称完成端到端任务清理验收。

## compat 版本、权限与 ABI 审查

逐方法阅读 compat/c,d,e,i。c.l 实为 SDK>26 或26预览版，compat/b 的接口选择不能简单解释为 Android10 的 ActivityTaskManager 切分；需结合反射 c0/m 的真实 TYPE，修正此前推测。c 还包含 EMUI/MIUI/Flyme/ColorOS/360/Letv/Vivo/Samsung 检测与预览版边界。异常 release R 表达式仍需 dex 核对。

d 提供不同版本 finishActivity 参数和 orientation 回退，JADX 父 Activity 循环最终 null 的可疑路径不直接融合。e 包含运行时权限子集、host grant 查询、guest target<23 且 host>=23 的门控、拒绝次数表（第一次记录0）和小于2的重试判断；应对照权限请求 UI 全链核对，不能只复制允许表。

i 的 ABI 扫描拒绝含 ../ 的条目，目录扫描合并全部 APK；native copy 分别尝试32/64 ABI，容忍 -114/-113，构造 handle 后强制 extractNativeLibs。当前项目需对照 split 原生库选择及多架构加载，而不是仅采用主 APK ABI。

client/k.U0 旧 target 兼容：target<9 permitNetwork，SDK>=24且host target>=24时调用文件URI死亡禁用；混淆分支同时出现24/104阈值，尚不确认实际分支。target<21 Message recycle 与 AlarmManager targetSdk 适配继续待审。此批仅审查，未作未经验证的行为移植。清单21项 reviewed-with-open-items、1000项 unreviewed。

## 原生库提取更新一致性

对照 compat/i 的有效 lib 条目扫描，收紧 entryAbi 为直接 lib/<abi>/<name>.so，排除 ../、嵌套和反斜线条目。发现 GuestNativeLibs 原先只比较长度，同尺寸升级会保留旧 SO；现比较 ZIP CRC 与目标文件 CRC，不同则重新提取。新增同长度不同内容升级和无效条目 ABI 测试。此项为本项目已证实缺口修复，不声称 GBox 使用同一 CRC 缓存算法。原子提取、旧库清理及32/64双目录仍未补齐。

验证：core:testDebugUnitTest（含新增原生库更新测试）及 app:assembleDebug 通过。未做真实应用升级后的 JNI 加载设备验证。

## 原生库单文件原子替换

GuestNativeLibs 更新先写同目录临时文件，fsync 并核对大小/CRC 后 ATOMIC_MOVE 替换目标，失败 finally 清理临时文件。故障注入测试覆盖读取异常及错误CRC均保留旧库；同尺寸更新测试继续通过。core:testDebugUnitTest 与 app:assembleDebug 通过。此为本项目一致性修复，不声称来自GBox相同算法。整组APK失败传播、旧库残留清理、跨进程提取协调及真实JNI设备加载尚未完成。

## 原生库提取错误传播

移除逐 APK 扫描/提取的静默 runCatching，失败携带 APK 文件名及 cause 抛 IOException，阻止返回部分成功结果。先完成所有 APK 目录扫描才开始写库；新增损坏配置 split 测试证明扫描失败时原有库未变化。core:testDebugUnitTest 与 app:assembleDebug 通过。提取阶段后续文件失败仍可能已有单文件替换，整组原子事务尚未实现；本阶段不宣称组级回滚完成。

## 初始化 tmpdir 与接口名称纠正

核对 reflect/android/app/c0 与 m：compat/b 实为 IApplicationThread$Stub / ApplicationThreadNative 适配，不是 ActivityManager/ActivityTaskManager；源码清单已纠正。client/k.U0 明确设置 java.io.tmpdir 到 guest cache；OpenGBox 在 Application 构造前设置当前 Context.cacheDir，避免 Java 临时文件仍走宿主缓存。这里使用真实实例缓存路径，未仿造 GBox 的虚拟路径裁剪。

另发现 GuestStorage(root) 使用 container/data/<pkg>#N，而 ContainerPaths.dataDir/uninstall 使用 container/users/<user>/data/<pkg>#N；现有用户数据位于前者，不能直接切目录。用户隔离、迁移及卸载真实数据清理需要统一方案，列为明确待修复项。AlarmManager.mTargetSdkVersion 和 Message.updateCheckRecycle 已确认反射目标，调用适用性与验证仍待完成。

验证：core:testDebugUnitTest 与 app:assembleDebug 通过；尚未设备验证 guest File.createTempFile 默认目录。

## 数据目录选择统一首阶段

GuestStorage 与 ContainerPaths.dataDir 共用 resolveDataDir，用户0已有 container/data/<instance> 时继续使用，其他情况使用 users/<user>/data/<instance>。启动与跨App provider 注入 app.userId；OBB导入和卸载因此命中同一实际目录。未搬移或删除现有账号数据。测试更新新安装路径，并验证已有副本数据保留、用户10不读取用户0旧数据；最终 core 单元测试与 debug构建通过。

限制：同时存在新旧目录时优先旧运行数据，另一目录的历史OBB未自动合并；旧目录迁移、进程协调与卸载双目录残留清理仍需完整方案。未进行真实账号数据设备验证。本方案是兼容现有数据的过渡路径，不宣称完成GBox用户存储全链融合。

## Facebook 专项与 proc maps 包名规则

完整阅读 p000/v2：仅 com.facebook.lite 且尚未命中时，在 InstrumentationLiteApp.callActivityOnResume 之后扫描。BaseDexClassLoader 遍历 dexElements；自定义 loader 递归深度<=4并用 identity set 防环。仅扫描类名长度<=12且不以 android/java/javax/dalvik/com/org/kotlin/io 前缀开头的类；要求静态同类型单例和实例Map字段，Map必须ConcurrentHashMap。非空表值需SparseArray字段；空表则要求(int)->具SparseArray字段对象的方法。包装Map.get在值含SparseArray且某非静态int为3时写1。延迟200、1000重试，命中后进程标志停止。该启发式依赖Facebook Lite版本，未有匹配APK设备验证，未移植。

完整阅读 p000/o1：仅Facebook katana，guest target>=35，且utils/c0.l门控成立，读取windowConfiguration，将不同的appBounds设为maxBounds。am/f约846及1321是配置入口，需继续核对具体消息类型/时机，不能笼统接到所有资源配置。

client/k.W0最终为指定包启用Native.setHookProcMaps：com.bpi.ng.app、com.db.pwcc.dbmobile、com.rcbc.mobilebanking、com.indivara.bpi、com.hanpass.remittance、com.funtomic.matchmasters、de.postbank.bestsign。包名单已识别，混淆分支及native过滤细节仍需独立验证，不将此方法视为所有针对这些App的完整优化。

本轮新增2项逐文件审查；无运行代码改动。清单23项reviewed-with-open-items、998项unreviewed。专项融合、原生实现和真实App回归仍未完成。

## Activity resume 专项与语言来源

完整阅读 c2：仅 com.arabbank.arabimobilev2 的 com.finanteq.finance.arabbank.ui.splash.SplashActivity，恢复后decor.post发送START_MENU、限定包、flags537395200、requestCode784，然后finish；进程一次标记，失败重置。此改变导航的专项需对应版本回归，不直接作为通用启动修复。

YouTube语言分支已解出 o2.f 为 com.google.android.apps.youtube.app.settings.SettingsActivity；InstrumentationLiteApp.a在该页面使用 context/f.d 的语言列表设置Locale默认首项。完整阅读context/f：__vlite_local_list__存locale_<package>语言标签；c仅返回保存值，d无保存值时走系统Locale服务；e忽略空列表和无变化；f记录宿主当前配置。当前项目没有等价按App持久化语言链，不能只复制Locale.setDefault导致与资源配置脱节。o2另含Chrome、Maps和配置transaction处理，仅部分阅读，整文件不标已审。

在com/vlite/sdk Java源码明文搜索未发现com.xingin相关条目，这只能说明当前搜索范围未命中，不能证明GBox无小红书专项（可能在混淆、native或动态配置）。小红书灰屏仍需设备复验，不能由上述其他App补丁推断修复。

新增2项逐文件审查；清单25项reviewed-with-open-items、996项unreviewed。本轮无运行代码修改。

## 小红书当前设备启动复验 2026-12-13 11:29

覆盖安装当前debug后启动com.xingin.xhs，engine.log主进程9465进入IndexActivityV2再到LoginDelaySplashActivity，Activity身份/资源/主题绑定均记录true，网络XML配置ready；OS前台为容器代理Activity07。主进程9465仍存活，另有widgetProvider与longlinkNew进程。

uiautomator两次返回null root，不能据此判定灰屏或页面内容。crash缓冲区11:29:19的com.xingin.xhs SIGSEGV属于pid10383而非9465，栈#00-04均libhoudini.so、fault dead241f；uiautomator pid10421另有退出时SIGSEGV。需进一步查派生进程角色及转译兼容，不将同名进程崩溃误报为主Activity崩溃。

本次复验没有获得可用UI节点，未证明登录页可交互或用户反馈灰屏已修复。下一步使用截图/线程状态检查主进程，再追踪派生进程Houdini故障。未清除任何App数据。

## 小红书截图与重启验证补充

截图 .verify/opengbox-xhs-current.png 确认11:30完整手机登录页，主进程9465存活；不是此前uiautomator null root所暗示的灰屏。强停宿主（保留数据）后重开，新主进程11078经过IndexActivityV2、LoginDelaySplashActivity与HalfWelcomeActivity。截图restart为启动页，restart2为短暂黑屏，restart3于11:32恢复完整登录页；主进程继续存活。证明当前版本可保留数据重启到登录入口，不能证明无启动延迟、登录后流程或所有协议场景已修复。未勾协议、未输入账号。Houdini派生进程异常仍独立待查。

截图为本地诊断产物未纳入源码提交，记录位置供复核；无运行代码变更。

## 数据目录解析边界

共享resolveDataDir此前可由GuestStorage直接传任意instanceName，绕过ContainerPaths.sanitize。新增非负userId与包名/可选#N实例目录校验，拒绝路径分隔、绝对路径、..及非法实例号。测试覆盖路径逃逸和#10合法实例；core:testDebugUnitTest及app:assembleDebug通过。未改动已有合法数据位置；组级迁移与目录并存合并仍待完成。

## GBox 路径布局完整审查

完整阅读context/j路径门面与context/s实现。GBox根为host dataDir/_root；区分data/user、user_de、system_ce、system_de、system/users/0，APK internal_app/self_app、lib/<arm|arm64>、oat/<arch>/base.odex。外部为sdcard/Android/data/media及obb；tmp/session_<id>提供安装会话，data/config/job.conf及sync用于后台状态。APK新目录使用随机~~前缀和随机后缀，旧目录MD5包名或包名+实例标识。K/c方法仍硬编码用户0，不据此宣称GBox支持任意Android用户号。

OpenGBox GuestContext.DeviceProtectedContext与native规则目前均将CE/DE合并，是历史为绕开Play direct-boot前缀异常的行为，不是GBox等价实现。Java层DE仅覆盖data/files/cache，database/sharedPreferences等仍沿用base。这是明确语义缺口，需要独立DE目录、完整Context接口、native路径规则和已有数据迁移一起处理；不能只切一个getFilesDir破坏现有Play数据。

GuestPathRules默认枚举0..4，与注释声称覆盖工作资料10+不符；后续应按真实用户/明确别名生成，不任意扩大映射。新增两项逐文件审查，清单27项reviewed-with-open-items、994项unreviewed。无运行逻辑改动。

## 启动 APK 集完整性

运行时、ApplicationInfo填充和跨App Provider loader原先用filter(isFile)静默丢失已登记split，会把不完整安装当作base-only启动。新增GuestApkFiles.requireComplete统一校验所有登记路径并保留顺序，缺失时明确文件名/包名。新增缺split拒绝、补齐后完整列表测试；core单元测试与debug构建通过。此为项目实际缺口修复，尚未涵盖APK签名/版本一致性或安装事务恢复；未删除任何实际split。

## 安装提交前 split 身份检查

依照compat/g.q整组版本校验的依据，AppInstaller.commit在任何现有文件删除/替换前解析全部split，拒绝无法解析、包名不一致或longVersionCode不一致的条目。覆盖容器导入和虚拟session共用commit入口。core单元测试与debug构建通过；尚无错误split设备注入测试，PackageManager对纯split解析的ROM行为需继续验证。签名一致性、splitName重复及依赖关系未覆盖，安装组事务仍未完成。

## split单独解析设备反证与回退

新增selectedSplitArchivesExposeMatchingIdentity设备测试，在真实Play安装的kajfosz.antimatterdimensions上失败：getPackageArchiveInfo(split-0.apk,0)返回null。因此64f78bd校验会误拒绝有效split，已撤除该提交中的运行校验，恢复正常安装兼容。测试在ROM不支持单独split解析时显式Assumption跳过，不将其作为一致性通过证据。需要基于AXML/PackageLite的新解析方案后再恢复包名/版本校验；签名和组事务依然未完成。此次失败证据改变实现方向，不能继续沿用PackageManager archive接口。

## AXML split身份解析设备验证

ManifestLauncher.Result新增packageName、versionCode、splitName；manifest整数属性支持TYPE_INT_DEC/HEX，并合并versionCodeMajor高32位。真实Play安装kajfosz.antimatterdimensions的配置split使用该解析器读取身份，设备selectedSplitArchivesExposeMatchingIdentity 1 test通过，无Assumption跳过；验证包名、版本匹配base且split名非空。core单元测试、debug/test APK构建通过，新版覆盖安装。安装前校验尚未恢复，下一步需抽出组校验并覆盖混包/重复split失败场景。签名及split依赖未涵盖。

## manifest身份组校验接回提交

ApkSetIdentity基于已验证AXML结果检查所有split包名、longVersionCode、非空splitName及名称唯一性，接入AppInstaller.commit且位于现有文件替换之前。单APK无split保持兼容。新增接受一致集合、拒绝混包/版本差异/无名/重复split的单元测试。签名证书、feature依赖、base本身不能是split等仍待校验，不宣称完整APK集验证。

验证：core:testDebugUnitTest（含新组校验测试）与app:assembleDebug通过。此前AXML读取真实Play配置split已设备通过；本轮安装提交拒绝错误集合未做完整设备事务验证。

## base身份提交前校验

ApkSetIdentity新增base检查：拒绝带splitName的配置/功能APK作为base，并要求manifest包名/版本与系统inspect结果一致。保留未声明versionCode默认0的Android语义；解析失败无包名仍拒绝。测试覆盖实际base、split伪base、版本差异、解析失败；最终core单元测试与debug构建通过。真实base与该新提交校验的设备端到端仍待补充，签名/依赖和事务未完成。

## 全部登记base身份设备回归

新增installedBaseManifestsAgreeWithFrameworkIdentity，遍历设备registry全部应用，将AXML包名/longVersionCode与系统base archive解析逐项比对，并确认splitName为空。覆盖当前设备的小红书、microG/Play/伴侣、helper、probe及Play下载应用。模拟器1 test通过（0.632s），无缺参数跳过；debug/test APK覆盖安装。只证明当前样本解析一致，不证明所有格式或真实提交事务通过，签名/feature依赖仍待补齐。

## split依赖元数据首阶段

对照compat/g约523-538保留usesSplitNames/configForSplit及k的SplitAssetDependencyLoader，ManifestLauncher新增uses-split name与manifest configForSplit解析。ApkSetIdentity在收集全部名称后检查非空依赖是否存在，避免输入顺序影响；测试覆盖配置/子feature缺父feature拒绝及父feature后置通过。隔离资源依赖图、环检测和依赖类型检查仍未实现，不宣称等价GBox SplitAssetDependencyLoader。

验证：core:testDebugUnitTest与app:assembleDebug通过。真实动态feature/configForSplit设备样本未验证；已有Play配置split身份解析验证不覆盖feature依赖图。

## split依赖环检查

ApkSetIdentity对已确认存在的依赖进行迭代拓扑消除，拒绝自环与多节点循环；不使用递归，避免异常大集合导致调用栈溢出。测试覆盖自环、二节点循环和共享父节点合法图；core:testDebugUnitTest与app:assembleDebug通过。依赖类型、isolatedSplits资源加载及真实feature设备验证仍待完成。

## split真实名称填充

compat/g.x按manifest splitName排序并一一绑定splitCodePaths，g.a写ApplicationInfo.splitNames/splitDependencies。当前运行时曾把容器文件名split-0当splitName，合成ApplicationInfo也未填名称。现两入口读取AXML真实名称，与现有路径顺序逐项对应；缺名称明确失败。尚未引入isolatedSplits加载器或排序迁移，避免单独重排名称使路径错位。运行时每次查询解析APK的成本后续应通过安装元数据持久化优化。

验证：core:testDebugUnitTest与app:assembleDebug通过。真实名称字段的ApplicationInfo设备断言尚未补充，已有AXML split名称读取设备测试仅覆盖解析层。

## ApplicationInfo split字段设备回归

扩展selectedSplitArchivesExposeMatchingIdentity，核对guest PM返回splitSourceDirs与登记路径一致，splitNames与每份AXML真实名称按索引一致。模拟器kajfosz.antimatterdimensions完整GuestComponentQueryTest 4 tests通过（5.065s），含全部base身份、split身份、批量一致性与组件/资源查询。debug/test APK覆盖安装。该范围未覆盖isolatedSplits独立资源和类加载，也未执行真实安装提交。

## feature标记解析准备

ManifestLauncher.Result保留manifest isFeatureSplit，支持AXML TYPE_INT_BOOLEAN（0x12）属性。此字段与GBox compat/g.x的ApkLite.isFeatureSplit对应。暂不启用类型拒绝规则，需核对旧格式/平台SplitDependencyLoader语义，避免仅凭默认false误拒绝合法split。资源隔离与依赖类型校验仍明确未完成。

验证：core:testDebugUnitTest与app:assembleDebug通过。尚无isFeatureSplit=true的真实设备样本断言；现有配置split设备回归未在本次改动后重跑，不能宣称feature解析设备完成。

## 多开复制完整APK集

createInstance曾filter(isFile)跳过缺失split，创建不完整副本。现复用GuestApkFiles.requireComplete，在创建目标目录/复制base之前验证源base与全部split；按已验证列表复制，失败不伪装为base-only成功。core单元测试与debug构建通过，已有缺split单测覆盖共享校验器；完整多开设备及复制中途回滚仍未验证。split元数据持久化尚未接入。

## split名称登记持久化

InstalledApp新增可选splitNames，AppRegistry写入/读取并兼容旧JSON缺字段；commit保存同次校验解析的名称列表，与splitPaths顺序一致。GuestApkFiles统一名称获取：数量、非空及唯一性有效时使用登记值，旧/无效记录回退AXML；运行时与Gms合成信息共用。createInstance的copy保留名称顺序。新增真实文件registry重载测试检查路径/名称顺序。core单元测试与debug构建通过；设备重载及完整依赖元数据持久化仍待验证/实现。未自动重写旧登记表。

## Native JNI桥完整Java审查与SO导出核对

完整阅读jni/Native.java。重定向先按源路径长度降序排序，再do_redirect并start_iobox_with_error；目录/文件规则分别补/去尾斜杠。正反向查询失败返回原路径；dont_redirect与dont_allow_access区分；启动fp传host包、参数、ART版本判断、SDK及配置字符串数组。Java一次标志在失败后仍置位，此行为不能无条件复制。库加载支持extractNativeLibs=false时自行解出core/loader，当前target>=29明确记录二进制执行限制。

原生声明范围还包括属性allow/block、IPv4/IPv6地址增删、filter/revert路径、音频录放回调、PID到UID映射、proc文件映射和状态开关。OpenGBox已有路径/属性/CIDR/proc部分，但反向查询、访问拒绝、音频及PID映射等未形成等价链。

使用NDK llvm-readelf --dyn-syms检查arm64 libvlitecore64.so，仅命中JNI_OnLoad（地址0x17f84，1524字节），未导出Java_*，说明需追动态注册表，不能把Java声明当作SO实现已反编译。client/k约1007路径revert与setAEnable受u0配置命中控制，需继续审u0，不能仅按包名猜测行为。

新增jni/Native.java审查记录；native机器码尚未完成，binary清单保持unreviewed。源码清单28项reviewed-with-open-items、993项unreviewed。本轮无运行逻辑修改。

## u0配置消费者映射

完整阅读p000/u0。e仅首次接收ad/a配置，r集合逐包构造/data/app/~~ + MD5(host sourceDir+guest pkg)的伪APK根；添加宿主APK目录、PID_SELF及外部_root路径filter。该路径与client/k的redirect/revert/setAEnable关联，原生语义尚待反编译。

已核对getter映射：ad/a.s(b集合)->u0.d->b(pkg)，PM/j据此选择ApplicationInfo.dataDir为/data/user/0/pkg，否则/data/data/pkg/；ad/a.u(d集合)->u0.f->j(pkg)，client/k.s0启动前开proc maps；ad/a.v(e集合)->u0.g->k(pkg)触发b4签名模式2；ad/a.t(c集合)->u0.e->i(pkg)触发模式1。ad/a.x(g集合)->u0.h，g(pkg)为反向contains，控制/data/self_app与lib路径映射。不能把这些名单当成同一种开关。

ad/a内存在静态默认包集合及序列化/加载方法，本轮只核对构造和getter，未完整审查来源/覆盖流程，整文件保留unreviewed；无证据证明这些值全部动态下发。小红书明文仍未在该默认构造中命中，不排除加密项或其他配置。下一步需解混淆常量与b4模式实现，避免复制未知含义规则。

新增u0逐文件审查，清单29项reviewed-with-open-items、992项unreviewed。无运行代码更改。

## b4模式语义纠正：AndroidKeyStore链

完整阅读b4与a4，纠正此前“签名模式”过宽描述：b4保存PackageInfo/进程名与位掩码，探测EC attestation能力，读取原KeyStoreSpi并构造AndroidKeyStore同名Provider包装器。a4复制原Provider条目，替换KeyStore.AndroidKeyStore SPI；能力不足时包装EC/RSA生成器并保存原算法别名。b4探测结束删除临时alias。o7相关方法进入证书/证书链处理，整文件及y0/z3尚未完整审查。

b4.b在插入包装Provider后又调用j恢复原Provider，JADX逻辑与成功标志存在疑点，必须回看smali/运行状态，不推断安装一直生效。当前OpenGBox的PackageManager签名应答不是该链的等价实现。此处只记录接口与消费者，不移植认证证书结果改写。原生容器兼容、Provider生命周期和合法KeyStore访问问题仍可独立分析。

新增2项逐文件审查，清单31项reviewed-with-open-items、990项unreviewed。本轮无运行代码改动。

## 安装文件预复制与错误传播

commit此前删除旧base/split后复制，并吞split复制异常继续登记成功。现先将base和全部split复制到独立staging，准备失败不触碰原安装；发布split失败明确返回Failure，不再登记缩短路径列表。输入原文件保留，finally式Result.also清理临时目录，也避免输入恰为已安装base时自删源。core单元测试与debug构建通过。发布阶段仍逐文件替换，错误可能留下部分新文件；完整组回滚/断电恢复、OBB事务及故障注入设备验证未完成，不能称完整原子安装。

## 自身文件覆盖安装设备回归

新增VirtualInstallerTest.reinstallsSelectedGuestFromItsOwnFilesWithoutLosingData（显式reinstallPackage参数），直接以已登记base/split作为输入，验证预复制避免自删源、所有文件存在、名称登记数量、virtualUid/slot保持和dataDir哨兵保留。模拟器kajfosz.antimatterdimensions 1 test通过（0.575s），test APK构建通过，新版覆盖安装。仅写入并删除专用测试哨兵，未清除App数据。该验证不覆盖磁盘故障、发布中断回滚或Play完整下载UI。

## 虚拟session按manifest选择base

VirtualInstallSessions.commit曾按base.apk或<package>.apk文件名猜base，且生成未使用payload.apks浪费磁盘/时间。现按AXML选择唯一无splitName且包名有效的base，校验非空session声明包名与实际一致；多个base或无base明确失败。删除无用ZIP生成。core单元测试与debug构建通过；任意上传名的真实公开Session commit回调设备测试未完成。seal/重复commit/写流存活/回调发送异常仍是明确缺口。

## session终态先于结果通知

commit此前sender.sendIntent失败会跳过状态写入，已安装session仍为open。现用AtomicFile先保存installed/failed、status与message，再隔离IntentSender发送异常并记录；metadata读取也走AtomicFile.openRead以恢复备份。最终core单元测试与debug构建通过。未有失效IntentSender设备注入测试；重复commit、并发metadata写、abandon竞态及session封存仍未补齐，不宣称会话状态机完成。

## session元数据文件隔离

公开Session openRead/openWrite与Binder传输此前可访问session.json，getNames也只排除主文件而暴露AtomicFile备份。新增SessionFileNames两入口共用，拒绝session.json及其点后缀保留文件，getNames统一隐藏这些内部文件。测试覆盖元数据/备份/路径逃逸拒绝及合法payload接受；core单元测试与debug构建通过。尚无公开Session设备拒绝断言；元数据锁、seal、回调与恢复全链仍未完成。

## 公开Session元数据隔离回归发现FileBridge关闭故障

扩展createsAndAbandonsOnlyPrivateSession，经真实公开Session拒绝session.json及bak/new读写，然后合法base写入、fsync、close。设备本次失败于合法流close：IOException Failed to execute close() across bridge（VirtualInstallerTest.kt:75），尚未到读回断言。因此不能宣称Session完整可用；需定位FileBridge关闭应答/FD生命周期。元数据拒绝断言此前执行未失败，但仅为本次序列局部证据。test APK构建通过，运行测试失败已明确保留，不隐藏或跳过。

## FileBridge ACK完整写入修复

关闭失败的协议原因候选为ACK分两次writeInt发送，框架FileBridgeOutputStream以单次read检查8字节，可能先读到4字节前缀。改为一次write完整8字节大端ACK。core单元测试/debug构建通过；覆盖安装后同一公开Session测试通过，覆盖保留文件拒绝、32KB写入/fsync/close/读回与abandon。再重复一次验证结果见命令记录。本修复不声称完成写流跟踪或commit封存。

## GBox安装session封存调用证据

定位server/virtualservice/pm/installer/d.java（IPackageInstallerSession.Stub）。M0在k锁内调用z0(commit)，首次提交遍历y写桥列表并要求每个e()为true，否则SecurityException Files still open；随后q=true封存、客户端进度l=1并w0更新。锁外递增active计数、设置提交标记与observer，首次封存通知管理器。generateInfo在同锁读取sealed=q、active=j>0、进度n。commit(sender,boolean)委托另一个commit重载。openWrite/openWriteAppMetadata统一经p0创建写桥。

当前OpenGBox缺少写桥登记、共享锁、seal与SessionInfo对应状态，需一起实现。此处只审相关方法，d.java整文件仍保留unreviewed；不声称已经核对全部安装会话逻辑。下一步核对p0/z0及写桥e实现，然后接入封存测试。

### 2026-12-13 — Installer writer/seal gate (partial)
- Reference: installer/d.java p0 registers bridges under the session lock; M0 rejects sealing while a bridge is open. installer/e.java closes the target and marks closed before sending command-3 ACK; exception/EOF cleanup also closes descriptors. This is selected-method evidence, not a completed review of d.java.
- OpenGBox now shares a process-wide gate across proxy instances, registers payload/metadata writers before returning the socket, rejects commit with open/failed writers, persists sealed state before scheduling installation, and rejects later writes/repeated commits. Normal close marks closed before ACK. SessionInfo exposes sealed state. Abandon closes writer sockets; abandon during commit is conservatively rejected until cancellation/rollback is implemented.
- Intentional divergence: broken writers reject commit rather than treating EOF cleanup as a successful close. Removed inaccurate signature-validation comment; signature verification remains outstanding.
- Validation: core unit tests and debug build passed; updated APK and instrumentation installed; existing public Session regression passed twice (0.119/0.122 s), covering write/fsync/close/readback and abandon. Open-writer commit rejection and repeated-commit behavior still need dedicated device assertions.
- Limits: gate/writer tracking is process-local, not cross-process coordination. Ownership, persisted writer leases, restart recovery, callbacks, complete Binder transport, rollback/cancellation and full end-to-end Play download/install verification remain open. No fresh Xiaohongshu agreement-flow test in this increment. Full GBox source/native audit remains incomplete.

### 2026-12-13 — Seal-gate device verification and destruction evidence
- Added public-API instrumentation `rejectsOpenWritersAndSealsBeforeAsyncCommit`: commit with an open writer rejects without sealing; writing/fsync/close still succeeds afterward; commit seals; later writes and repeat commit reject; invalid payload reaches persisted failed state. Device passed in 0.087 s. No installed guest was modified.
- Further selected GBox d.java methods: R0 rejects unprepared/sealed sessions; A0 sets sealed+destroyed and closes every bridge before optional staging removal; abandon invokes A0 and reports -115 unless u indicates a completed/applied state; u0 records result then notifies observer and manager. Current OpenGBox rejects abandon during commit, so equivalent cancellation and completion callbacks remain an explicit gap.

### 2026-12-13 — Installer manager callback-chain evidence
- Read f.java nested b/c/d and s0 selected methods: manager uses a Handler/RemoteCallbackList for created, badging, active, progress, finished; registration cookies carry virtual user IDs and dispatch filters message.arg2 against the cookie. Completion invokes observer separately and schedules manager cleanup. s0 enforces 1024 sessions per installer UID and emits created after insertion. Observer maps legacy install status to public status/message and preserves SESSION_ID/PACKAGE_NAME/LEGACY_STATUS and optional OTHER_PACKAGE_NAME.
- OpenGBox register/unregister remain no-ops; user-scoped callback routing, active/progress accounting, owner UID quota, status mapping and completion cleanup remain unimplemented. f.java is only partially reviewed; obfuscated alternate branches require smali confirmation before transplanting exact constants/control flow.
- Extended device tests: canceled IntentSender still leaves failed terminal state; abandoning a session with an open writer removes staging and does not resurrect the session. VirtualInstallerTest reports OK (5 tests), 0.137 s; two optional reinstall/repair tests return without opt-in arguments, so this run validates three active tests only.

### 2026-12-13 — Independent installer facade prerequisite
- Found OpenGBox IsolatedPackageInstaller.create mutated the host PackageManager cached PackageInstaller.mInstaller on every call. Different virtual views could overwrite the shared transport; this must be removed before binding installer identity/callback routing.
- Added JNI construction on an attached native thread for independent PackageInstaller objects, trying the attribution-tag constructor then the older three-argument constructor. No fallback mutates the host. Ordinary reflection enumeration returned no constructors on this Android 15 device (temporary diagnostic test failed and was removed); JNI construction succeeded. Older constructor fallback has not been device-tested.
- Validation: core unit tests/debug/AndroidTest builds passed; APK installed; three active installer tests passed in a five-test run (two opt-in tests skipped by early return). Dedicated facade regression passed 0.103 s: host and virtual objects differ, two virtual facades differ, host cached object identity is unchanged, and host session IDs are unchanged. Callback/user identity work remains outstanding.

### 2026-12-13 — Installer identity and session visibility
- GuestPackageManager now passes the caller InstalledApp package/user into the independent installer facade. Session metadata persists installer package/user. getMySessions filters owner, getAllSessions/getSessionInfo filter virtual user, open/abandon/mutation require owner. Legacy records default to host installer/user 0; legacy Play sessions will not be silently attributed to a guest.
- Device regression `sessionViewsRespectInstallerAndVirtualUser` verifies own-session visibility, same-user peer visibility through getSessionInfo but not getMySessions, other-user query hiding, and peer/other-user open+abandon rejection. Build/core tests passed; installed APK; six reported installer tests passed 0.132 s, four active and two opt-in early returns.
- Secondary-user commit deliberately fails before install: AppInstaller.installSession currently hardcodes default user and registry identity remains package+instance (without user), so forwarding user alone would overwrite identity. Full multi-user package/instance registry and installation are still required. Ownership currently distinguishes package+user, not instance ID or virtual UID; cross-process locks and callbacks remain outstanding.

### 2026-12-13 — Created/finished callback integration (partial)
- Implemented installer callback registration/unregistration, Binder death removal, independent Handler dispatch and root+virtual-user filtering. Session creation emits created; abandon of open sessions emits failed finished; asynchronous commit emits finished only after terminal metadata persistence, independently of IntentSender delivery.
- Public SessionCallback device regression passed 0.273 s: created then abandon-finished(false) delivered to registering user, no event delivered to another virtual user. Core unit tests/debug/AndroidTest builds passed; APK installed.
- Limits: callback registry is process-local, so cross-process subscribers still require a central Binder installer service. Active/progress/badging notifications, completion callback device coverage for actual commit, unregister queued-event semantics and owner/instance UID routing remain incomplete. Registration ignores requested framework user argument in favor of the facade's bound virtual user. No claim of full GBox manager equivalence.

### 2026-12-13 — Client staging progress
- GBox d.w0 normal arithmetic path (also present in smali around lines 8777-8801) weights client progress by 0.8 and internal progress by 0.2; M0 completes client progress on seal. Obfuscated alternate arithmetic paths are not copied.
- Implemented finite/clamped client staging progress, additive transport handling, persistence, progress callbacks, SessionInfo progress, seal progress 0.8 and successful terminal progress 1.0. Internal install substeps currently remain coarse (0.8 to 1.0), not full GBox equivalence; GBox notification threshold behavior is not replicated.
- Core tests/debug/AndroidTest builds passed; installed APK; device installer suite OK (7 tests), 0.334 s, five active/two optional early-return tests. Public Session.setStagingProgress(0.5) verified SessionInfo.progress == 0.4. Progress callback values/order and active-session counting still need dedicated validation; full source/native audit remains incomplete.

### 2026-12-13 — Session active handles
- GBox d.open increments atomic handle count and emits active at 0-to-1; close decrements and emits inactive at zero; commit adds an install-held reference; generateInfo exposes count > 0. Selected-method reference only.
- OpenGBox now tracks process-local open handles plus an independent committing hold, exposes SessionInfo.active, emits active transition callbacks, and makes each facade handle close idempotent. Terminal completion/abandon clear active accounting. The separate commit hold prevents a client close from making an in-flight installation inactive.
- Core tests/debug/AndroidTest builds passed; APK installed; seven reported installer tests passed 0.333 s (five active, two opt-in early returns). Dedicated assertions verify inactive before open, active with overlapping handles, repeated close does not decrement twice, inactive after final close. Cross-process handles, restart/death accounting, active callback order and session-ID reuse/stale-handle interaction remain open; not full GBox equivalence.

### 2026-12-13 — Durable session ID allocation
- GBox f.q0 chooses random positive IDs, retries live-map collisions and bounds attempts. OpenGBox previously chose current directory max+1, immediately reusing a deleted highest ID; stale session handles could affect new active accounting or payloads.
- Replaced directory-only allocation with an AtomicFile high-water mark under an OS file lock plus the process gate. Existing numeric directories seed migration; IDs are persisted before session creation, gaps are allowed, overflow/corrupt counters fail rather than silently reuse. This deliberately uses monotonic IDs rather than copying GBox randomness.
- Core/debug/AndroidTest builds passed; APK installed; device installer suite OK (8 tests), 0.461 s, six active/two optional early returns. New regression confirms deleted IDs are not reused through a new facade and closing an old handle leaves the new session intact/inactive. Cross-process contention is protected by the lock in code but has not yet been exercised by a multiprocess device test. Full session lifecycle locking, recovery, callbacks across processes and remaining GBox audit remain open.

### 2026-12-13 — Typed install result status (partial)
- Reviewed installer/a.java status names and c(int) instruction dump plus d(status,message): invalid APK -2 maps public invalid(4); older SDK -12 maps incompatible(7); internal -110 remains generic failure. GBox observer f.d also carries LEGACY_STATUS separately from public status.
- InstallOutcome.Failure now carries a legacy code (default internal error); session validation/manifest identity failures identify invalid APK, minSdk rejection identifies older SDK. Session notification and terminal metadata preserve legacy/public codes separately. Other failure sites remain generic until typed at source; no parsing of localized error strings.
- Core/debug/AndroidTest builds passed; APK installed; eight reported installer tests passed 0.406 s (six active/two opt-in early returns). Invalid-session regression verifies persisted public invalid and legacy -2 even with canceled result sender. SDK incompatibility and delivered Intent extras still lack dedicated device coverage. Storage/conflict/ABI/blocked/abort mapping, symbolic message prefix and full status mapper are pending; full GBox audit/integration remains incomplete.

### 2026-12-13 — Complete reference legacy-to-public groups
- Extracted a dedicated InstallStatus mapper matching GBox a.c instruction dump and smali groups: success, aborted/verification, incompatible, conflict, storage, invalid, generic fallback. GBox maps USER_RESTRICTED(-111) to incompatible(7); retained that observed behavior rather than assuming blocked(2). Unknown/internal codes remain generic. Symbolic message prefix remains pending.
- Fixed split identity rejection in AppInstaller to carry invalid-APK(-2), matching the base validation branch.
- Mapping group unit test plus core suite/debug build passed. Initial build overlapped correction of -111 and failed with stale compiled blocked(2); subsequent sequential rebuild passed and XML confirms zero failures. APK installed; installer device suite OK (8 tests), 0.367 s, six active/two opt-in early returns.
- Mapper coverage does not mean all failure producers emit typed codes: storage/ABI/conflict/abort source classification and end-to-end Intent delivery coverage remain incomplete. No fresh Play waiting or Xiaohongshu agreement-flow verification this increment; overall GBox audit/integration remains active.

### 2026-12-13 — Job service framework contract
- Device inspection found no pending private install sessions and only instrumentation installer logs; this is insufficient to locate the actual Play waiting condition.
- Revisited GBox compat/n: dequeue-side replacement preserves work ID, grants and delivery count while adapting Intent; that integration remains pending.
- Removed hardcoded IJobService start/stop transaction IDs in ContainerJobService; resolve framework Stub constants at runtime as already done for callbacks. Resolve JobParameters.callback with IBinder signature first, then legacy IJobCallback, covering the native field lookup fallback rather than relying on Java reflection ignoring JNI signatures.
- Core tests/debug/AndroidTest builds passed; APK installed; extended JobCallbackContractTest passed 0.109 s and verifies distinct positive start/stop constants plus callback codes/field types. This is framework contract evidence only: no real guest job lifecycle/dequeue roundtrip or fresh Play download test. Full GBox/native audit and cross-process installer remain incomplete.

### 2026-12-13 — Pending-job identity restoration
- GBox job/f.getAllPendingJobsForList filters virtual UID via job/a.c and returns restored jobs via job/a.j when requested; getPendingJob maps virtual ID to host then restores. job/a serialization details remain to be reviewed.
- Found GuestJobScheduler returned host proxy components/IDs directly. Added parcel-copy restoration of guest ID/component/extras and package+namespace filtering; routing metadata is removed from query results. Submission now records namespace alongside the existing routing fields.
- Core/debug/AndroidTest builds passed; APK installed; JobCallbackContractTest OK (2 tests), 0.113 s. New real OS scheduler regression schedules a one-hour-delayed fixture job, verifies original ID/component/business extras and absence of routing metadata through single/list queries, and cancels it in finally. No guest job execution occurs. Namespace isolation is implemented but not separately tested; mapping remains process-preference based without virtual UID/instance/user isolation, and rewrite still drops several JobInfo attributes. Work dequeue adaptation/full execution roundtrip remain open. Full container audit/integration remains active.

### 2026-12-13 — Preserve complete JobInfo on submission
- Reviewed job/a.a and h: GBox parcel-clones JobInfo, adds virtual identity routing extras and replaces only job ID/service; Android 28-30 additionally changes required-network UID. OpenGBox's Builder reconstruction omitted transient extras, network estimates, triggers and other versioned attributes.
- Replaced Builder reconstruction with parcel-copy plus explicit ID/service/extras replacement through NativeFields. Original caller JobInfo remains unchanged. Android 28-30 network UID adaptation remains unimplemented and untested.
- Core/debug/AndroidTest builds passed; APK installed. Initial enhanced fixture was invalid because network estimates lacked a required network; corrected fixture to require any network. Two device tests then passed 0.222 s, verifying real scheduler query roundtrip preserves download/upload estimates, transient payload, original component/ID and business extras. Triggers/persisted/priority and full job execution/dequeue remain unverified; multi-user mapping and full GBox audit/integration remain incomplete.

### 2026-12-13 — Strip job parameter routing envelope
- GBox job/a.d removes its internal ID/UID/component extras from guest JobParameters. OpenGBox previously restored jobId but forwarded internal routing extras unchanged.
- Added shared JobRoutingExtras guest-copy cleanup used by pending JobInfo restoration and forwarded JobParameters. Only the four known routing fields are removed; business data stays intact and original host parameters retain routing data for callback handling.
- Core/debug/AndroidTest builds passed; APK installed; two job contract/query device tests passed 0.083 s. Test also confirms JobParameters.extras field type resolves. Actual guest onStartJob receipt of sanitized parameters is not yet exercised; no claim of full lifecycle/dequeue verification. Metadata key collision handling, virtual UID/instance mapping, central session service and full GBox/native review remain open.

### 2026-12-13 — Remove obsolete success-only job bridge
- Reviewed remaining selected job/a methods: host ID is abs(hash(virtualUid + "_" + jobId)); restored JobInfo is a parcel copy with original ID/component and routing fields removed. Hash collision and MIN_VALUE handling are not evident here; not copied as a replacement for durable allocation.
- Found obsolete JobSchedulerBridge.install still implemented success-only schedule/enqueue and swallowed cancel, while ContainerEngine currently installs VirtualJobScheduler instead. Removed the unused fake scheduling implementation, retained its status Result type used by diagnostics, and corrected SystemServiceHooks entry to describe actual routing. This is cleanup of a dormant contradictory path, not proof of fixing live Play waiting.
- Core/debug build passed; APK installed; two real scheduler contract/query device tests passed 0.258 s. SharedPreferences job-ID allocation remains unsafe across processes and lacks virtual UID/instance/user identity; central job mapping and full execution/dequeue tests remain required. Full GBox audit/integration remains active.

### 2026-12-13 — Non-allocating job lookup/cancel
- GuestJobScheduler getPendingJob/cancel called the allocating hostId helper, creating persistent mappings for nonexistent jobs. Split those paths into existing-mapping lookups; unknown IDs now return null/no-op without allocating.
- Core/debug/AndroidTest builds passed; APK installed; two job device tests passed 0.201 s. Real scheduler fixture additionally snapshots mapping preferences, queries/cancels an unknown ID and verifies no changes. Namespace isolation, multiprocess allocation/migration and virtual UID/instance ownership still need further work. This increment does not resolve SharedPreferences cross-process consistency or prove Play waiting fixed.

### 2026-12-13 — Transactional host job-ID mapping
- Replaced GuestJobScheduler SharedPreferences allocation/read/list operations with SQLite mappings keyed by the existing package/namespace/job ID identity. Write transactions serialize allocation and UNIQUE host IDs reject accidental duplicates. Unknown lookup/cancel remains non-allocating. First creation migrates existing integer preference entries without renumbering; conflicting legacy host IDs fail migration rather than silently misroute cancellation. Conflict recovery still needs implementation.
- Core tests/debug build passed; APK installed; existing two real scheduler contract/query device tests passed 0.129 s, exercising migration/open, schedule/query/cancel. This run does not prove multiprocess contention, simultaneous first creation, migration collision recovery or reopen persistence; dedicated coverage is still required. Database helpers are per facade and lifecycle/pooling should be reviewed.
- GBox uses virtual-UID hash IDs; this project intentionally retains durable collision-checked allocation. Virtual UID/user/instance keys, legacy collision recovery, full lifecycle/dequeue and complete GBox/native audit remain pending.

### 2026-12-13 — Concurrent mapping connection verification
- Added real SQLite device test using four worker threads and independently opened helpers: 16 distinct identities receive unique IDs; reopened helper returns each persisted mapping; eight concurrent allocations for one identity return exactly one ID. Helpers close in finally; executor shuts down. Fixture mappings use UUID prefix and remain as allocation history (no OS jobs are created by this test).
- AndroidTest build passed; installed test APK; JobCallbackContractTest OK (3 tests), 0.189 s. This strengthens independent-connection transaction/reopen evidence but is same-process concurrency, not multiprocess or simultaneous-first-create proof. Legacy conflict migration recovery, shared helper lifecycle and virtual UID/user/instance identity remain outstanding. Full GBox audit/integration remains active.

### 2026-12-13 — Namespace scheduler isolation verification
- Added Android 34+ real-scheduler regression with the same guest package/job ID in two namespaces. Verified each query returns its own business marker, default namespace excludes both, and cancelAll in one namespace preserves the other's task. Delayed fixture jobs are canceled in finally.
- AndroidTest build passed; installed test APK; four JobCallbackContractTest tests passed on Android 15 in 0.287 s. This verifies namespace query/cancel isolation for the explicit guest scheduler path only, not the global Binder scheduler path or pre-34 emulation. User/instance identity, multiprocess allocation, real guest execution/dequeue and complete GBox source/native audit remain outstanding.

### 2026-12-13 — Replacement job connection cleanup
- Reviewed ProxyJobService selected start/stop paths: worker Handler removes prior host-ID context and stops it before binding replacement; params capture original host callback, restore virtual ID, strip routing extras. Reviewed e acknowledgeStart/Stop, bind, callbackEmpty, completeWork, jobFinished, l0/m0/n0: completion unbinds idempotently; bind failure/start errors have explicit cleanup. Other e methods and custom service transport still require review.
- ContainerJobService now stops and cleans any existing context for the same host job ID before replacing its active entry. Existing identity guards keep delayed callbacks from cleaning the replacement. This fixes an evident connection-table leak; same-ID restart behavior still requires a real lifecycle test.
- Core/debug build passed; APK installed; four existing job contract/query/mapping tests passed. These do not exercise replacement binding or actual guest onStartJob. GBox network-change/transferred-byte requests, work adaptation, bind-failure cancellation differences and full lifecycle coverage remain open, as does full container/native audit.

### 2026-12-13 — Drained job work queue cleanup
- Further e.java review: stopJob is idempotent, invokes guest stop then unbinds; immediate unbind alone is therefore not evidence of divergence. dequeueWork forwards host ID, adapts nonnull work with compat/n, and unbinds when null; exceptions stop the job. CustomJobService wraps a custom Binder engine and forwards network/byte request callbacks, still not fully reviewed.
- ContainerJobService now detects a null typed dequeueWork reply and schedules connection cleanup, preserving original reply bytes/position. Existing same-parameters identity guard protects replacements. Intent adaptation and work metadata handling are still pending.
- Core/debug build passed; APK installed; four existing job device tests passed. These do not execute the new dequeue branch, so reply preservation and real drained-queue cleanup require dedicated instrumentation before equivalence can be claimed. Full job lifecycle, multiprocess mapping, App-specific optimizations and native audit remain incomplete.

### 2026-12-13 — Dequeue reply preservation verification
- Extracted drained-work reply inspection into JobWorkReply used by ContainerJobService, retaining Parcel position in finally.
- Added Android Parcel instrumentation for null work, nonnull work with Intent/business extras, and SecurityException reply. Verified empty detection, caller-readable original payload, exception propagation and original dataPosition restoration in each case.
- Core/debug/AndroidTest builds passed; APK installed; five job device tests passed 0.506 s. This validates reply inspection, not the real callback Binder/queue-to-unbind lifecycle. Work Intent adaptation, real service execution, multiprocess mapping, user/instance routing and complete GBox/native audit remain incomplete.

### 2026-12-13 — Callback forwarding failure cleanup
- GBox e.dequeueWork catches callback errors and stops/unbinds; e.onServiceDisconnected clears remote service and idempotently unbinds. Network-change forwarding has a stopped guard; this remains pending in OpenGBox.
- Found callback proxy exceptions/false transact returned without scheduling lifecycle cleanup. ContainerJobService now posts fail(params) for false delivery or exceptions and rethrows the original exception; existing identity guard prevents stale callbacks from affecting replacement executions. Failure currently requests retry, unlike some GBox no-retry branches; retry policy needs explicit failure classification.
- Core/debug build passed; APK installed; five existing job device tests passed 0.392 s. They verify reply exception preservation but do not inject a failing callback through a running guest service, so actual failure-to-cleanup behavior remains unverified. Full lifecycle/work adaptation, multiprocess identity and broad GBox/native audit remain active.

### 2026-12-13 — Running job network-change forwarding
- Read job/b.java Handler dispatch and IJobService weak-reference stub sections, plus deprecated JobServiceProxyStub. Custom engine separates start/stop from acknowledgement and forwards network changes/byte requests; legacy stub explicitly finishes/cancels obsolete host jobs and returns zero byte counts. These selected sections do not complete b.java review.
- Added ContainerJobService.onNetworkChanged forwarding through runtime-resolved IJobService transaction only when an active bound guest service exists, using existing parameter ID/callback/routing restoration. Errors log without changing running-job retry policy, matching GBox's guarded best-effort network notification.
- Core/debug build passed; APK installed; five existing job tests passed. Actual network-change receipt is not covered; network-update parameter identity versus original execution cleanup guard must be reviewed before full lifecycle equivalence. Byte request transport, custom acknowledgement semantics, work adaptation, real guest execution and full GBox/native audit remain incomplete.

### 2026-12-13 — Stable execution identity for refreshed parameters
- GBox ProxyJobService.t updates stop parameters/callback while retaining its per-execution context. OpenGBox cleanup identity guard compared JobParameters references; callbacks built from a refreshed network/stop parameter object could not clean the original active execution.
- Dispatch now distinguishes event parameters from the original execution token. Network/stop forwarding captures current execution; callback completion/failure cleanup uses that token, while serialized parameters and host callback still use the incoming event. Delayed callbacks from replaced executions remain guarded by identity.
- Core/debug build passed; APK installed; five existing job device tests passed. Refreshed-parameter lifecycle behavior still needs an actual callback-injection test; existing tests cover contracts/query/Parcel behavior only. Full job execution, byte requests, work adaptation and complete GBox/native audit remain open.

### 2026-12-13 — Job helper source inventory reconciliation
- Fully read and hash-verified job/JobWorkItem.java and job/l.java, marked reviewed-with-open-items in source inventory. Wrapper only parcels a nullable framework JobWorkItem; it performs no Intent/grant/work-ID transformation. l is the single host-ID context-removal listener. No duplicate wrapper is needed for OpenGBox direct framework transport; work adaptation remains specifically compat/n on dequeue.
- Inspected job/d legacy Binder interface selected generated transaction paths and job/f enqueue signature; d full review remains incomplete, so it stays unreviewed. Prior output truncation is not counted as full review. Full native and broader container review remains outstanding; these two helper reviews do not prove job lifecycle completion.

### 2026-12-13 — Work Intent envelope decoding evidence
- Fully read/hash-verified p000/l1.java; inventory now records its review with open items. It requires a selector carrying the original Intent and restores component/package/selector/flags/data/type; outer ClipData can supply missing original ClipData. Optional activity mode reads caller/request/options/fill-in. It attaches original/base extras for a later merge.
- Read selected c4.f: applies class loader, combines fill-in with base extras (base overwrites duplicate fill-in keys), then replaceExtras; this is a separate step. c4 full file remains unreviewed. job/f.enqueue passes the work item unchanged after routing JobInfo. Thus work envelope production happens elsewhere and must be traced before transplant.
- OpenGBox currently passes ordinary unwrapped JobWorkItem through enqueue and Binder reply; l1 returns null without selector. Blindly adding compat/n would break ordinary jobs. No runtime change this increment; producer/URI/grant/classloader pipeline and end-to-end work-item tests remain required. Full GBox/native audit remains incomplete.

### 2026-12-13 — Located enqueue work envelope producer
- Fully read/hash-verified p000/l.java; selected t7 enqueue hook invokes l.a(proxy identity, framework work, virtual package) before h2 IPC. Adapter calls utils/f.d with type 4, creates replacement work and copies mWorkId/mGrants/mDeliveryCount; marker guard uses top-level hasExtra while producer stores original Intent in selector, a discrepancy requiring runtime/smali verification before copying guard behavior.
- Read selected utils/f.d/e/f: d cloneFilters Intent, retains source bounds/ClipData and URI grant flags, encodes package/component in MIME type, routes to PendingServiceProxyStub and puts original Intent/type/target/identity in selector. e supports activity fill-in/options/caller/data; f rewrites URI-bearing data/ClipData/output/STREAM, but its call relationship to enqueue is not proven. utils/f full review remains incomplete.
- This establishes the enqueue-to-dequeue envelope pair; no runtime change yet because OpenGBox has no equivalent work envelope producer. A paired implementation must preserve modern network estimates and URI grants rather than reconstructing only the three legacy fields. Full work roundtrip, URI authority routing and broad GBox/native audit remain open.

### 2026-12-13 — Current versus legacy job clients
- Fully read/hash-verified reflect/android/app/job/d.java, p000/h2.java and deprecated p000/d8.java; marked reviewed-with-open-items. h2 routes through the current virtual job Binder service with virtual UID (host fallback before init), unwraps ParceledListSlice and returns failure/empty defaults on exceptions. d8 is legacy service/wrapper compatibility, not a separate optimization to port.
- Work reflection helper declares Intent-only constructor plus work ID/grants/delivery fields; it does not preserve modern network estimates/chunk size when creating replacement work. This confirms copying the helper literally would regress newer work metadata. A paired OpenGBox envelope should copy the complete work before replacing Intent and preserve runtime-only grant fields as needed.
- Source audit only this increment; no runtime change/test. Inventory now has 37 reviewed-with-open-items and 984 unreviewed Java files; reviewed does not mean integrated. Unified virtual UID routing, actual enqueue/dequeue execution and full native/App compatibility review remain outstanding.

### 2026-12-13 — Full scheduler hook method registration
- Fully read/hash-verified p000/t7.java including string decoder and all nested hook bodies. Ran its decoder algorithm locally: cancel, cancelAll, getAllPendingJobs, schedule, scheduleAsPackage, getPendingJob, enqueue, getAllPendingJobsInNamespace. utils/c0.j selected method gates API >=34 or 33 preview; cancel/getPendingJob shift ID argument accordingly.
- Namespace list hook reuses h2 UID-wide query, without namespace filtering visible in this class; preserve OpenGBox's verified namespace isolation rather than copy this limitation. scheduleAsPackage routes c0.m-selected targets through h2, otherwise superclass and converts SecurityException to failure; target predicate/superclass full semantics remain unresolved. enqueue integrates l envelope before current service IPC.
- Source-only increment; no runtime change/tests. Inventory now 38 reviewed-with-open-items, 983 unreviewed Java files. Global Binder path in OpenGBox remains inconsistent with explicit GuestJobScheduler (ID/user/instance/namespace routing), requiring unification and real execution tests; full App/native audit remains outstanding.

### 2026-12-13 — Guest job component ownership
- Found explicit GuestJobScheduler unconditionally stored guestPackage while retaining job.service.className; a foreign component would silently become a same-class component in the caller package. Added package ownership rejection before host-ID allocation/routing. This restores a basic framework scheduling invariant; it is not inferred as a GBox-specific optimization.
- Core/debug/AndroidTest builds passed; APK installed; five job device tests passed 0.263 s. Fixture verifies foreign-package component throws SecurityException and ordinary real scheduler query path still passes. Service existence/enabled state/BIND_JOB_SERVICE permission checks through virtual PM remain missing, along with shared-UID policy, instance/user identity and global Binder path unification. Full GBox audit/integration remains active.

### 2026-12-13 — Job/network reflection declaration review
- Fully read/hash-verified reflect/android/app/job/a,b,c; compat/h; reflect/android/net/g,i. JobParameters callback is declared IBinder, consistent with Android15 device evidence. JobInfo routing mutates extras/ID/service; NetworkRequest capabilities expose setSingleUid used only in the observed SDK28-30 job branch.
- setStopReason, JobInfo setPriority/setFlags are declarations without calls found in the targeted job module/context scheduler search; do not infer active tuning from declarations. compat/h supports both list constructor and legacy append/lastSlice ParceledListSlice construction; current project only uses list constructor.
- Source-only increment, no runtime modifications/tests. Inventory actual totals printed from JSON: 43 reviewed-with-open-items, 978 unreviewed. SDK28-30 network UID behavior, legacy slice fallback, actual job execution/work grants, global Binder consistency and full native/App-specific audit remain outstanding.

### 2026-12-13 — Job mapping helper lifetime and instance-routing evidence
- GuestContext supplies instanceId but constructs scheduler with package only. CrossProcClient.ServiceRequest serializes caller/target package, class and Intent URI; ContainerBrokerService.processIndexFor resolves registry.find(packageName) default instance. Therefore adding instance only to job mapping would still execute the default instance. Full protocol/broker/agent/service-host identity must be carried together; this is not fixed by this increment.
- Reuse JobIdStore by absolute database path per process, retaining application Context. Guest scheduler/namespace facade creation no longer opens an unbounded number of helpers. Direct constructor remains available for independent-connection tests, which close their helpers.
- Core/debug build passed; APK installed; five existing job device tests passed. No resource-count or multi-instance execution test yet. Virtual UID/user/instance routing, central installer/session transport, real work execution and full GBox/native audit remain outstanding.

### 2026-12-13 — Coordinated service-instance migration scope
- Read current CrossProcProtocol request serialization, CrossProcessBroker routing/forwarding, ProcessAgent dispatch and selected GuestServiceHost bind/create/lookup paths. Confirmed instance identity is lost at multiple independent boundaries, including package-only process-name keys and service running maps, not only scheduler metadata.
- Added service-instance-routing.md with observed call chain, required coordinated changes and concrete two-instance lifecycle/job verification. No runtime change; this prevents presenting a mapping-key-only patch as multi-instance correctness. Full implementation and fixture execution remain pending, alongside GBox source/native audit and original Play/Xiaohongshu issues.

### 2026-12-13 — Cross-process Intent payload loss reproduced
- Current client/Broker/Agent uses Intent.toUri/parseUri across four-string requests, including bind/start and separately serialized watch/unwatch messages. Added device regression proving nested Bundle and ClipData are dropped by that transport while typed Parcel preserves payload, URI and flags.
- AndroidTest build passed; installed test APK; CrossProcIntentContractTest passed 0.010 s. This is a reproduced defect, not a runtime fix. Need versioned typed-Intent protocol across every request writer/reader/forwarder plus payload classloader handling and instance identity; changing only bind would desynchronize WATCH notifier parsing.
- This can affect service binding payloads generally, but no evidence yet ties it to the specific microG/Play failure. Full GBox audit, paired work envelope and original App runtime verification remain incomplete.

### 2026-12-13 — Typed Intent service protocol v2
- Migrated every production CrossProcClient bind/start/unbind/watch/unwatch writer, Broker forwarder and Agent reader to one versioned typed-Intent payload. Request retains legacy URI field only as source-level helper fallback; wire no longer encodes Intent URI. Unsupported versions fail explicitly; installed package replacement restarts all in-app endpoints together.
- Watch/unwatch/unbind now retain the captured Intent too, preserving process routing hints previously lost by null-URI serialization. Explicit instance/user identity is still absent and must be carried separately.
- Core/debug/AndroidTest builds passed; APK installed; CrossProcIntentContractTest passed 0.005 s through actual writePayload/readRequest, preserving nested Bundle/ClipData/flags and a following notifier Binder. This is Parcel contract coverage, not real Broker-to-Agent lifecycle verification. Guest custom Parcelable classloader handling, Binder payload limits and full service-instance routing remain open. No fresh microG/Play/Xiaohongshu functional verification this increment; full GBox audit remains active.

### 2026-12-13 — Separate process routing from business extras
- Typed Intent protocol exposed a classloader hazard: Broker/Agent read process routing from business extras before guest classloader exists. Added protocol v3 explicit processName field; sender captures local routing hint, Broker/Agent consume metadata without querying incoming Intent extras. All writers share writePayload, so watch notifier placement remains consistent.
- Core/debug/AndroidTest builds passed; installed APK/test; protocol device test verifies explicit processName alongside nested Bundle/ClipData/flags and trailing Binder. Guest custom Parcelable loading at final service delivery remains unresolved; explicit metadata does not by itself solve payload classloader or instance ownership. Full GBox/native audit and functional App issues remain incomplete.

### 2026-12-13 — Guest service Intent extras classloader
- GuestServiceHost previously delivered typed cross-process Intent to onBind/onStartCommand without setting guest loader. Added setExtrasClassLoader(instance.loader) immediately at onBind and both start-command delivery paths, before guest code reads extras. Routing/component resolution before instance creation must still avoid business extras; nested/ClipData Intent classloader propagation remains unverified.
- Core/debug build passed; APK installed; existing protocol device test passed. It only covers framework Bundle/ClipData, not a guest-defined Parcelable. Real custom-Parcelable service fixture and Broker/Agent lifecycle coverage remain required. No claim that microG/Play/Xiaohongshu behavior is fixed; full source/native audit and service-instance routing remain incomplete.

### 2026-12-13 — Ordered cross-process bind/unbind requests
- Found CrossProcClient cached-thread-pool allowed UNBIND/UNWATCH to overtake BIND/WATCH; main-thread connection delivery also ignored whether the binding was removed/replaced. Changed client I/O to a serial executor and suppresses connected callback when current connection no longer owns that Binding. Queued bind is retained before queued unbind to avoid decrementing a remote reference that was never created.
- Core/debug build passed after final edit; APK installed. No real delayed-Broker cancellation test yet. Outstanding races include death notification lookup by connection, duplicate bind on same ServiceConnection, failed-bind remote decrement, and death-watch removal keyed by component rather than notifier. Serial I/O also means slow Broker requests delay later client operations; bounded timeout/cancellation policy needs verification. Full service instance routing, GBox audit and App functional regressions remain open.

### 2026-12-13 — Binding-specific death notifications
- CrossProcClient remote notifier previously resolved the current Binding by ServiceConnection, allowing a delayed old death event to notify a replacement. Notifier now captures the exact Binding; local/remote dedup uses AtomicBoolean, and main-thread map iteration uses synchronized access.
- Serial unbind task repeats local unlink after queued bind finishes, covering Binder/recipient arriving after the caller already removed the binding. Immediate unlink remains for already-connected cases.
- Core/debug build passed; installed APK; existing Intent protocol device test passed. No delayed bind/death race instrumentation yet, so concurrency behavior is code-reviewed rather than runtime-proven. Component-keyed remote unwatch, duplicate binds, failed-bind reference balancing and full instance routing remain open; original App failures/full GBox audit remain incomplete.

### 2026-12-13 — Per-notifier remote death watches
- DeathWatchRegistry previously replaced every observer of the same process/component and removed all matching observers on unwatch. Registry now deduplicates and removes by notifier Binder too; client UNWATCH sends its notifier, Broker requires it. Independent clients watching one component no longer overwrite each other's registration.
- Updated logical tests to retain both independent observers, deduplicate repeat registration and use exact token removal. Initial test compilation caught a missed legacy remove call; corrected it and reran core/debug successfully. APK installed. Real multi-client process-death Binder test remains pending; notifier death cleanup/protocol version bump for changed UNWATCH payload still need review. Full instance lifecycle/GBox integration remains incomplete.

### 2026-12-13 — Observer isolation device regression and protocol v4
- Added Android Binder-token registry test: duplicate registration deduplicates, foreign token cannot remove, exact unwatch removes only its observer, second observer remains in process-death drain. Two IPC device tests passed before/after protocol update; this uses real Binder objects but does not kill a remote process.
- Bumped request version to 4 to explicitly include notifier-bearing UNWATCH contract introduced previously. Core/debug build passed; APK installed. Production endpoint version is strict; all in-app processes restart on package replacement. Actual Broker multi-client death dispatch and notifier death cleanup remain unverified/unimplemented; full service-instance routing and GBox/native audit remain active.

### 2026-12-13 — Binding failure callback ownership
- Failure delivery had a second main-thread post after checking ownership, permitting cancellation/replacement between check and actual callback. fail now captures Binding and checks current ownership inside the final posted runnable.
- Null Binder is reported through ServiceConnection.onNullBinding with the real component, rather than onServiceConnected with empty ComponentName/null Binder. ContainerJobService implements onNullBinding; compatibility of all guest-facing connection adapters still needs runtime verification.
- Core/debug build passed; APK installed; existing two IPC contract/registry tests passed. These do not exercise delayed failure delivery or real Broker failure, so dedicated failure fixture remains required. Failed-bind reference balancing and complete service-instance/GBox/native integration remain incomplete.

### 2026-12-13 — Real Broker null-binding regression
- Added CrossProcClient test binding an uninstalled fixture service through the live Broker. Asserts captured client log reaches the BIND transaction result (binder=false), distinguishing it from failure to connect Broker; verifies onNullBinding with original component, successful local unbind and no later callback during observation window.
- AndroidTest build passed; installed test APK; three IPC tests passed 1.088 s. Broker result=false still does not prove Agent creation/dispatch (Broker may fail to connect Agent), and queued remote unbind completion is not observed. It validates real client/Broker failure reply and callback ownership path only. Successful custom-Parcelable service fixture, cancellation/death races and full instance/GBox/native integration remain required.

### 2026-12-13 — Service connector wait termination
- Reviewed SelfServiceConnector: timeout already unbound, so no duplicate timeout fix needed. Interrupted await leaked binding; null-binding/binding-died callbacks did not release latch and waited full timeout. Added interrupt cleanup with restored interrupt flag, terminal callback latch release, distinct null-Binder diagnostic, nonnegative timeout and main-thread wait rejection.
- Core/debug build passed; APK installed; three IPC tests passed including live Broker failure binding. Interruption/null-Broker-service callbacks are not directly injected, and success bindings intentionally remain held (connection lifecycle ownership still needs review). Main-thread call sites must use async routing; no claim of full service lifecycle completion. Full GBox/native audit and original App verification remain active.

### 2026-12-13 — Connector terminal-event fault injection
- Added device test with controlled Context bind callbacks for onNullBinding, onBindingDied and interrupted await. Each completes within a three-second bound despite a ten-second timeout, returns null, unbinds exactly once; interrupted worker retains interrupt flag.
- AndroidTest build passed; installed test APK; four IPC tests passed 1.051 s. Fault injection exercises actual SelfServiceConnector logic with simulated Context callbacks, not OS process death; success-binding ownership and cancellation races still need end-to-end fixture coverage. Full GBox/native audit, multi-instance service routing and original App verification remain incomplete.

### 2026-12-13 — Avoid remote unbind after null result
- CrossProcClient serialized unbind now sends remote UNWATCH/UNBIND only after its queued bind actually returned a nonnull Binder. Previously a failed bind could decrement another client's component-only service reference. Canceled successful bind still receives Binder before serial cleanup, so remains balanced.
- Core/debug build passed; APK installed; four IPC device tests passed 1.068 s including Broker null result/unbind. Test does not inspect remote reference counts. GuestServiceHost may increment before returning null onBind, so server-side null-binding reference policy remains to be fixed; per-binding remote tokens are still needed for exact balancing. Full GBox audit/instance routing/App verification remain incomplete.

### 2026-12-13 — Server null-binding reference balance
- GuestServiceHost.bindAndGet incremented connections even when cached onBind result was null. It now checks Binder first, disposes unstarted/unreferenced null-binding service, and increments/registers successful remote bindings only. Added missing registry.onBind to balance existing remote onUnbind bookkeeping.
- Core/debug build passed; APK installed; four existing IPC device tests passed. Missing-service Broker test does not create a service whose onBind returns null; explicit null-returning guest fixture and registry/reference assertions remain required. Same-process null-binding policy, original unbind Intent, precise remote binding tokens, instance routing and full GBox/native audit remain incomplete.

### 2026-12-13 — Activity envelope distinguished from service records
- Fully read/hash-verified server/virtualservice/am/s.java: it serializes original Intent, ActivityInfo, user ID and token into proxy extras; decoder reads the same fields and logs broad failures. This is an Activity launch envelope, not service binding bookkeeping, and must not be used as evidence of service reference semantics.
- Selected reads of am/t (process record wait/initialization), am/r (resource/theme cache), IntentSenderData and targeted service searches remain partial and are not marked fully reviewed. Service record ownership needs tracing through actual am/u bind/unbind delegation. No runtime change/tests this increment. Original App faults, full lifecycle integration and native audit remain unresolved.

### 2026-12-13 — GBox per-binding identity evidence
- Selected am/u.bindService resolves virtual ServiceInfo, initializes its declared process, obtains framework IServiceConnection, creates proxy/v.c bind envelope and binds host proxy with q connection wrapper. unbind resolves original connection wrapper and unbinds it, not package/class alone. am/u full review remains incomplete.
- Fully read/hash-verified proxy/v.java and am/q.java. v.c assigns unique MIME identity using PID and AtomicInteger plus package/class, carries original IServiceConnection/Intent/flags; proxy choice includes foreground service type on SDK29+. q caches wrappers by original connection Binder under synchronization. Actual envelope fields and callback translation in proxy/d and servicehook/utils/b remain to be reviewed.
- No runtime change/test this increment. Evidence supports per-binding tokens in OpenGBox instead of component-only remote reference decrements. Source inventory actual reviewed-with-open-items count is 46 (975 unreviewed); reviewed does not mean equivalent integration. Full service instances, original App failures and native audit remain outstanding.

### 2026-12-13 — Remote per-binding token transport
- Protocol v5 adds an explicit Binder bindingToken. Client BIND/UNBIND/WATCH/UNWATCH carry the binding notifier identity; Broker forwards payload unchanged. Agent registers successful remote bindings by token and only decrements the recorded component once on token removal; duplicate unbind no longer decrements another client's reference.
- Core/debug/AndroidTest builds passed; installed APK/test; four IPC device tests passed. Successful multi-client service token lifecycle is not covered. Token registration check+insert is not atomic across concurrent Binder requests yet; caller-token death cleanup and component resolution for implicit requests require further work. This is partial per-binding identity, not complete multi-instance service routing or GBox equivalence.

### 2026-12-13 — Atomic duplicate binding reservation
- Agent token containsKey check followed by bind+put allowed concurrent duplicate BIND to increment references twice. Added concurrent-set reservation before service creation; null/exception removes reservation, successful unbind releases it. Guest lifecycle calls are outside any token-map monitor to avoid blocking main-thread reentrant callbacks.
- Core/debug build passed; APK installed; four existing IPC tests passed. Duplicate successful bind is not runtime-tested; concurrent UNBIND while BIND is pending is not fully handled (normal client serializes requests), so a complete token state machine/caller-death path remains required. This increment must not be labeled fully race-free or complete GBox lifecycle equivalence.

### 2026-12-13 — Pending binding cancellation state
- Replaced separate pending-set/component-map with per-token BindingState. Concurrent unbind marks pending state canceled; bind completion releases a successful reference and returns null if canceled. Completed state removal atomically claims component once, avoiding duplicate decrement. Guest lifecycle calls execute outside state monitors.
- Core/debug build passed; APK installed; existing four IPC tests passed. Successful bind/cancel interleaving is still not directly injected; caller death, implicit component identity, exceptional cleanup after service creation and full multi-instance routing remain open. This is not a complete Binder ownership state machine or full GBox equivalence.

### 2026-12-13 — Remote unbind main-thread affinity
- Rechecked token cancel/complete interleaving: synchronized state transfers release responsibility to bind completion or unbind, not both. No duplicate-release patch was needed from that review.
- Found unbindComponent ran under host monitor on Binder thread and could wait for main-thread destruction, risking guest callback reentrancy deadlock. It now posts/waits before acquiring host monitor, then mutates reference/registry and destroys on main, matching bindAndGet thread routing.
- Core/debug build passed; APK installed; four existing IPC tests passed. Actual bound-service onUnbind/onDestroy affinity/reentrancy remains untested; 90-second queued task timeout cancellation and startAndForget thread routing still need attention. Full GBox/native audit and original App functional verification remain active.

### 2026-12-13 — Remote start lifecycle main-thread routing
- startAndForget had the same Binder-thread host-monitor/main-wait hazard as remote unbind. It now posts/waits before taking monitor, then creates service and invokes onStartCommand on main with guest Intent classloader. Bind/start/unbind remote entry paths now share this thread-affinity pattern.
- Core/debug build passed; APK installed; four existing IPC device tests passed. No successful remote start fixture yet; start return-value/error semantics and timed-out queued task cancellation still need work. Full instance/user routing, token death cleanup, real guest job/service lifecycle and broad GBox/native audit remain incomplete.

### 2026-12-13 — Service dispatcher and MediaBrowser compatibility
- Fully read/hash-verified servicehook/utils/b,a and media/MediaBrowserServiceCallback. Dispatcher wrapper unwraps server/h service Binder/component, optional descriptor adapter, and forwards versioned IServiceConnection signatures. It ignores null Binder; retain explicit OpenGBox onNullBinding semantics rather than copy silent failure.
- New compatibility finding: SDK36 or SDK35 preview gate manually connects cross-package framework MediaBrowser using guest context package/root hints and a dedicated callback. Callback restores browser state/root/extras/token, wraps ISessionController and delays onConnected 500 ms; failure/children delegate reflectively. Requires SessionControllerProxy review and appropriate version-device tests before integration.
- Source-only increment, no runtime/test changes. Actual reviewed-with-open-items count: 49 (972 unreviewed). Descriptor adapter registrations, media proxy, service envelopes, full lifecycle/instance identity, original App faults and native audit remain open.

### 2026-12-13 — SessionController proxy semantics and defects
- Fully read/hash-verified MediaBrowser SessionControllerProxy. Most playback/control/callback registration methods replace caller package with context/i.f; prepare and volume methods pass arguments through. context/i.f selected source reads environment field d; semantic host/guest provenance still needs initialization tracing.
- Smali confirms playFromMediaId calls prepareFromMediaId and playFromSearch Java calls prepareFromSearch; do not copy these as intended playback behavior. Getter fallback reads token.mBinder, while MediaBrowser callback installs this same proxy into that field, so empty/null fallback may recurse. Preserve the original controller explicitly in any port and test null metadata/package/session-info/tag cases.
- Source-only increment; no runtime/test changes. Inventory now 50 reviewed-with-open-items, 971 unreviewed. Media branch requires SDK36/35preview device coverage; original microG/Play/Xiaohongshu issues, full service lifecycle and native audit remain outstanding.

### 2026-12-13 — Complete service envelope fields
- Fully read/hash-verified proxy/d.java nested start/bind/stop envelopes. Bind carries ServiceInfo, original Intent, flags, user_id, bind_key and IServiceConnection Binder; start restores implicit component from envelope; stop carries component, user, start_id and token. These support explicit execution/connection identity, not package-only routing.
- Located actual bind envelope consumers in proxy/StubService.java around onBind/onUnbind (622/943); no full review claimed yet. TelecomStubService and proxy/c also construct envelopes and need separate scope checks. No runtime change/tests this increment. Inventory now 51 reviewed-with-open-items, 970 unreviewed; service execution/instance migration and full native/App audit remain incomplete.

### 2026-12-13 — Intent-grouped service binding lifecycle
- Read selected StubService.onBind/onUnbind and client/virtualservice/g.java through nested d.stopServiceIfNecessary. Stub validates initialized process, user and connection, honors AUTO_CREATE (with separate h override), sets guest extras loader, then delegates binding record. Stub also contains descriptor-specific GMS/Play Binder adapters; full method/string decoding remains incomplete.
- g.d groups bindings by Intent.filterEquals. Each group stores original Intent, client Binder set, cached service Binder and rebind state. Same-filter bind reuses Binder; empty Rebind group invokes onRebind; new filter invokes onBind. Exact client removal triggers onUnbind with original Intent at last client, records its boolean, then destroys only when not started and total client count <=0. StopSelf startId is checked against current startId. RemoteCallbackList posts caller-death cleanup to main; remaining cleanup method i still needs review.
- Current OpenGBox caches one Binder per component and calls onUnbind(Intent()) during destruction, so per-filter binder/rebind lifecycle is a concrete integration gap. Per-binding tokens added earlier do not solve it. Need coordinated same-process/remote groups and fixture asserting two actions, same-filter extras, onUnbind/onRebind and started-service survival.
- Source-only increment; neither StubService nor g.java is marked fully reviewed. Full GBox/native audit and original Play/microG/Xiaohongshu functional verification remain incomplete.

### 2026-12-13 — Complete guest service registry source review
- Finished client/virtualservice/g.java remaining methods; hash verified and inventory marked reviewed-with-open-items. Registry uses per-process ComponentName records, startup/last-active timestamps, virtual UID/process RunningServiceInfo views, proxy foreground notification forwarding. RemoteCallbackList death posts to main then removes connection Binder from all groups.
- Death sweep g() requires both getClientCount() <=0 (bindings list size) and total clients <=0; i() removes Binder members but not groups. Thus existing empty groups may prevent destruction on caller death; smali/runtime verification is needed before porting that condition. Normal onUnbind uses total clients and started state instead. No automatic assumption that GBox behavior is universally correct.
- Source-only increment, no runtime modifications/tests. Inventory now 52 reviewed-with-open-items, 969 unreviewed. Intent-group lifecycle implementation, precise token death cleanup, full instance routing, original App functional regressions and native audit remain outstanding.

### 2026-12-13 — Caller binding-token death cleanup
- Agent now links each reserved binding token to death before service binding. Death posts the shared cancellation routine to main; successful bindings release their reference, pending bindings retain cancellation until completion. Explicit unbind, null result and exception remove death links. Service lifecycle calls remain outside state monitors.
- Core/debug build passed; APK installed; four existing IPC device tests passed. None kills a caller with a successful binding, so actual cross-process death/reference cleanup remains unverified. Implicit resolved component, exceptional post-creation cleanup, full Intent-group lifecycle and instance routing remain incomplete. Broad GBox/native audit and original App failures remain active.

### 2026-12-13 — Preserve resolved component in remote binding token
- Introduced GuestServiceHost.RemoteBinding(component,binder) and bindResolved; existing bindAndGet callers retain Binder-only wrapper. Agent records resolved component rather than requested package/null class and uses it for cancel/death cleanup. Implicit binding no longer depends on unbindComponent's arbitrary first-package-service fallback in this path.
- Core/debug build passed; APK installed; four existing IPC device tests passed. Successful implicit service resolution/cleanup fixture is still missing; callback ComponentName sent to client still derives original request and needs separate handling. Per-Intent lifecycle, instance/user identity and full GBox/native audit remain incomplete.

### 2026-12-13 — Retain first bind Intent for destruction callback
- Running service record now snapshots the Intent used for its initial onBind. Existing destruction onUnbind callback receives a copy with guest extras loader instead of an empty Intent.
- This is partial data preservation in the current single-Binder-per-component model, not full GBox filterEquals grouping: multiple filter groups, last-client onUnbind timing, started-service rebind and avoiding onUnbind on unrelated destruction remain unresolved.
- Core/debug build passed; APK installed; four existing IPC tests passed. No successful service callback fixture covers the saved Intent yet. Full lifecycle/instance routing, original App verification and native audit remain active.

### 2026-12-13 — Caller-scoped service Binder wrapper cache
- Fully read/hash-verified proxy/b.java including failed-decompile instruction dump. Ordinary wrapper cache uses unwrapped base Binder and updates exposed Binder; isCallerScoped GMS adapters bypass reuse. Removed wrappers enter a pool. Selected StubService.c holds component and service Binder via server/h interface; client connection wrapper unwraps them.
- Important integration constraint: never globally deduplicate caller-scoped adapters solely by underlying Binder. Pool lifecycle, wrapper reuse while remote holders survive, gms/proxy/a scope policy and full StubService adapters need review; pooling is not automatically a safe optimization.
- Source-only increment, no runtime change/tests. Inventory now 53 reviewed-with-open-items, 968 unreviewed. Full Intent-group services, caller isolation, native audit and original App runtime verification remain incomplete.

### 2026-12-13 — Caller-scoped SplitInstall behavior
- Fully read/hash-verified gms/proxy/a and k. Base only stores Binder/default non-scoped flag. k is the caller-scoped SplitInstall adapter selected in StubService: transaction 2 parses requesting package, typed Bundle module list, optional Bundle and callback Binder; bound caller package must match before virtual UID resolution/identity forwarding. Finally restores Binder identity and recycles rewritten Parcel.
- Locally decoded k string cipher: module_name, language, [a-zA-Z]{2,3}, config. It derives Locale language, adds missing config.<language> modules and preserves module/options/callback fields. This is language split delivery compatibility, not Google login auth or a generic GMS identity rule. UID resolver c0.R and identity helper i still require independent review/device contract validation before integration.
- Source-only increment; no runtime changes/tests. Inventory now 55 reviewed-with-open-items and 966 unreviewed. Actual SplitInstall delivery, per-caller adapter selection, original Play waiting/microG login/Xiaohongshu failures and full native/container audit remain incomplete.

### 2026-12-13 — Binder identity scope provenance
- Fully read/hash-verified gms/proxy/i.java. Identity token encodes UID high32/PID low32, forwarding replaces thread Binder identity within try/finally and restores original. Delegate is a local Binder; this is not evidence that arbitrary remote system authorization can be changed. OpenGBox BinderIdentity/IdentityScope already implements the same primitive with explicit PID masking.
- Selected c0.R resolves package UID through virtual PM with current proxy user; SplitInstall uses that result only after caller package match. StubService selected identity wrapper creation uses process UID/PID. c0 full review/adapter selection remain incomplete.
- Source-only increment, no runtime/test change. Inventory now 56 reviewed-with-open-items, 965 unreviewed. Caller provenance, service Intent-group lifecycle, original App faults and complete GBox/native audit remain outstanding.

### 2026-12-13 — Idle grace policy provenance correction
- Current GuestServiceHost local unbind delays destruction 20 seconds, remote unbind destroys immediately; both miss onUnbind at last-client transition when started service survives. Existing comment incorrectly implied GBox used/required this grace policy. Corrected source comment: observed GBox normal path destroys when not started and total clients zero; OpenGBox grace is its own prior Play endpoint workaround, with no equivalence claim.
- Before changing timing, implement coordinated filter-group lifecycle and validate Play endpoint service registration survives legitimate onBind/onRebind. Removing grace alone or adding onUnbind without corresponding rebind risks regressing downloads. No runtime behavior changed this increment; no build required for comment-only edit. Original Play/microG/Xiaohongshu verification and full source/native integration remain incomplete.

### Service start generation guard (2026-12-13)

Compared client/virtualservice/g.java stopServiceIfNecessary: a numbered stop must match the latest startId; -1 is unconditional. GuestServiceHost now records the dispatched ID in both local and remote start paths and rejects stale stopSelf requests before changing started state. This prevents an older asynchronous request from stopping a newer service start. Core unit tests and debug APK assembly passed offline. No new live guest service lifecycle test was run; per-filter binding groups/onRebind and runtime Play/Xiaohongshu verification remain open.

### Destroy callback ownership (2026-12-13)

GuestServiceHost previously posted destruction to main, then executed the same callback on the calling thread after a five-second timeout while the original remained queued. Removed this duplicate/off-main fallback. A delayed callback stays owned by main. Destruction also checks the Running record identity and clears its idle timer, local connection records and pending foreground requirement. GBox g.d.callDestroyLocked confirms main-thread onDestroy dispatch; its unbounded wait under lock is not copied. Offline core unit tests and debug assembly passed; delayed-main runtime coverage remains missing. Binding-group lifecycle is still open.

### Live Xiaohongshu wake-lock failure (2026-12-13)

Covered installation and actual probe.launch of com.xingin.xhs produced a Mars WakerLock SecurityException: host UID 10051 lacked android.permission.WAKE_LOCK (15:03:53, main guest PID 23692). GBox decoded AndroidManifest.xml declares this normal permission; OpenGBox did not. Added the host permission. Debug APK assembly and covered device installation passed; dumpsys package now reports WAKE_LOCK granted=true. Relaunch PID 24977 and widget child 25309 were alive and the latest 1000 log lines contained no matching permission denial or FATAL EXCEPTION. This limited sample does not prove that the guest retried acquiring its lock, nor that agreement/gray-screen behavior is fixed. Historical dead241f/Houdini crashes were not a new main-process crash in this run.

### Power/alarm attribution audit (2026-12-13)

Fully read and hash-verified p000/z1.java, p000/m8.java and compat/m.java. j1 registration associates z1 with IPowerManager and m8 with IAlarmManager (selected registration lines only, not full j1 review). Decoded z1 registrations: wakeUp, acquireWakeLock, acquireWakeLockWithUid, updateWakeLockWorkSource and FUJITSU-only acquireWakeLockWithLogging. z1 clears the first WorkSource; several acquisition adapters suppress InvocationTargetException wrapping SecurityException and return 0. Base b8 adapters and OEM argument layout still require review; suppression is not successful lock acquisition and must not be copied as a success guarantee.

Decoded m8 registrations: set, setTime, setTimeZone, getNextAlarmClock. set rewrites leading String caller on API24+, clears WorkSource, retries args[3]=-1 behind c0.g after failure, then logs/returns 0. setTime returns false on API21+, setTimeZone is a no-op; getNextAlarmClock applies b8.l whose decompilation requires smali review. This is not a complete virtual alarm scheduler. compat/m temporarily sets Binder calling WorkSource UID on API29+ and restores it in finally; context.a.d provenance remains unverified.

Added power/alarm as MISSING in the runtime capability inventory, rather than reporting complete coverage while omitting known gaps. No new power/alarm adapter has been integrated. source-inventory.json now has 58 reviewed-with-open-items and 963 unreviewed (1021 total); native inventory remains outstanding.
### Initial power adapter integration (2026-12-13)

Added PowerServiceAdapter before service cache eviction: standard acquireWakeLock/acquireWakeLockAsync use host package at argument 3 and strip WorkSource; updateWakeLockWorkSource strips WorkSource. Release and all other methods forward unchanged. Unlike GBox SecurityException suppression, opted into strict forwarding in ServiceBinderSpoofer so the actual system error propagates without retry/default fake success. Existing adapters keep their prior default behavior. This is partial: WithUid, OEM logging, previously cached managers and raw Binder transport remain uncovered; power capability stays MISSING until runtime verification. Core unit tests/debug build run; no real lock-acquisition assertion yet.

### Power adapter device contract (2026-12-13)

Built/installed current debug and test APKs; PowerServiceContractTest passed 1 test on emulator-5554. Obtained IPowerManager via adapted ServiceManager entry and invoked releaseWakeLock(null,0): actual IllegalArgumentException propagated through reflection, proving strict forwarding does not turn this system failure into a default success. A host PowerManager partial lock acquire(5000)/release pair updated isHeld as expected. isHeld is client state, not an independent dumpsys power assertion. This test does not yet prove guest-package rewrite, nonempty WorkSource stripping, or cache-eviction routing; it does not validate original App faults. Capability remains partial/MISSING.

### Power acquisition hidden-API verification gap (2026-12-13)

Attempted a device test invoking adapted IPowerManager.acquireWakeLock with guest package com.xingin.xhs and nonempty foreign WorkSource, checking dumpsys power registration/release. Device reflection exposes only asBinder, goToSleep, goToSleepWithDisplayId, isInteractive, isWakeLockLevelSupported, nap, reboot, releaseWakeLock; acquireWakeLock is filtered. The attempted test failed before acquisition and was removed rather than skipped/reported passing. Prior contract proves releaseWakeLock strict error forwarding only; host PowerManager isHeld is not evidence that acquisition enters the dynamic proxy. Must verify generated proxy dispatch of filtered interface methods and manager cache routing, or replace this path with a suitable adapter. Initial power adaptation remains unverified for its central acquisition behavior; no original App fix inferred.

### Framework-dispatched power acquisition (2026-12-13)

Extended PowerServiceContractTest to inject the adapted IPowerManager into a real PowerManager mService, restoring original in finally. Public WakeLock.acquire now exercises framework dispatch despite acquisition method reflection filtering. Device test passed 1 test (0.08s): dumpsys power current Wake Locks section contains test tag while acquired and excludes it after release. Initial whole-dump search incorrectly matched historical ACQ/REL events and was corrected to current-lock section after inspecting dumpsys. Confirms real acquisition/release through injected interface, not guest package/WorkSource mutation or automatic cache eviction. Those remain open along with original App faults.

### Foreign WorkSource device path (2026-12-13)

PowerServiceContractTest now sets nonempty WorkSource UID12345 before acquire, then changes it to UID12346 while held through public WakeLock.setWorkSource. Injected adapted interface completes both operations; current dumpsys lock section confirms held after each and absent after release. Device test passed 1 test, 0.117s. Test does not independently assert server WorkSource contents or establish negative-control failure with the unadapted service. Attempt to mutate guest mPackageName was rejected by hidden-field access before acquisition; removed that unsupported assertion. Thus package rewrite and automatic cached-manager routing remain unverified; this is no claim original App faults are fixed.

### Power manager cache routing (2026-12-13)

Replaced manual mService injection in PowerServiceContractTest with production ServiceCacheEvictor.evictAll(context), then reacquired PowerManager and asserted its mService is the adapted interface. Full foreign WorkSource acquisition/update/current-system-lock/release test passed on device, 1 test 0.103s. Demonstrates cache eviction routes this tested Context to adapter; does not retarget previously retained manager objects or other ContextImpl caches, nor prove SpoofRuntime ordering in every guest process. Guest package rewrite/OEM/WithUid remain open.

### Semantic proxy installation ownership (2026-12-13)

Checked SpoofRuntime/GuestAppInstance call sites: normal installation receives host application Context and runs before guest service creation; its process-level installed guard prevents ordinary repeat installs. ServiceBinderSpoofer previously inserted serviceName into installedServices before Proxy creation/cache publication, so a failed install incorrectly made SystemServiceTapInstaller skip the service. Moved registration after cache assignment. This fixes diagnostic/observer ownership, not runtime retry of SpoofRuntime's early installed flag. Duplicate explicit adapter install and retained Context/manager references remain open.

### Package argument selector evidence (2026-12-13)

Selected b8.java j/k/f/j sections and matching smali confirm b8.f uses utils.a.T: last exact String argument; b8.j(n) uses utils.a.K: nth exact String, counted from one. Hence z1 acquireWakeLock selects second String (normally package after tag), while acquireWakeLockWithUid uses last String. context/i.f reads environment.d; this inspection alone still does not establish its writer provenance. Do not blindly copy last-String selection onto modern signatures containing historyTag. OpenGBox standard acquisition now verifies token/flags/tag/package argument shape before package mutation. Other fields and real system errors preserved. Core unit tests/debug/test assembly passed; covered APK installs and power device contract passed 1 test 0.107s. b8/utils.a/j1 only selectively read, inventory not promoted. Broad App compatibility and full audit remain open.

### System caller package initialization provenance (2026-12-13)

Fully read/hash-verified context/i.java plus selected initializer smali. f() returns singleton.d; s(Context) writes d=context.getPackageName(), b=Process.myUid(), c=Process.myPid() once before j=true. SDK i.j(Context,d) calls s before choosing client/server implementation. server/b.b(ContentProvider) calls it with provider.getContext(), a host provider initialization path. Thus package rewrite targets initialization Context identity, distinct from client.k virtual package lookup. All external SDK callers/context wrapping are not exhaustively traced. b(Application) can replace stored Context without changing d, so do not recompute identity from mutable guest Application.

Important correction to earlier open provenance: context/a.d used by compat/m is declared static final int 578875, not dynamically initialized host UID. Temporary Binder WorkSource attribution to this constant is not proof of kernel caller UID impersonation and should not be transplanted as a real UID. Only that constant declaration was inspected in context/a; rest remains unreviewed. source inventory now 59 reviewed-with-open-items, 962 unreviewed. No runtime edit or original-fault verification in this increment.
### Wi-Fi helper and real availability (2026-12-13)

Fully read/hash-verified client/hook/service/wifi/a.java: base helper clears first WorkSource before forwarding; derived b applies b8.q when compat.c.l (SDK>26 or26preview). b8.q semantics still unreviewed. b/c Wi-Fi hook reads were truncated/selected and are not marked fully reviewed or decoded. OpenGBox WifiSpoofer falsely returned enabled=3, scan-always=true and enhanced-power-reporting=true regardless actual adapter state. Removed these fabricated status/capability replies so existing forwarding queries the real service; scan/config isolation remains unchanged. Core unit tests and debug build passed; no device Wi-Fi off/on comparison yet. Permission/error behavior of generic non-strict forwarding remains a separate limitation. Inventory 60 reviewed-with-open-items,961 unreviewed; full integration and original App faults remain open.

### Host Wi-Fi query permission (2026-12-13)

Follow-up to real Wi-Fi availability forwarding: neither app nor core manifest declared ACCESS_WIFI_STATE, while GBox decoded manifest does. Added this normal permission so genuine host Wi-Fi queries are not denied solely because the container omitted it. Debug build/covered install passed; device dumpsys package confirms ACCESS_WIFI_STATE granted=true. This validates permission grant only, not off/on state parity, caller package rewriting, scan/location access, or resolution of Play/Xiaohongshu faults.

### Wi-Fi real state device comparison (2026-12-13)

Added WifiServiceContractTest: captures original WifiManager wifiState/isWifiEnabled/isScanAlwaysAvailable, installs WifiSpoofer, evicts cache, confirms distinct refreshed manager backed by dynamic Proxy, compares all three values and rechecks original for state changes. Built/installed instrumentation APK; test passed 1 test 0.008s. cmd wifi status reports enabled, scan only available while enabled; this run does not toggle network or prove disabled-state behavior. No scan data/location privilege, WorkSource, guest package attribution or original Play/XHS workflow assertion.

### Independent Wi-Fi scanner stub (2026-12-13)

Fully read/hash-verified client/hook/service/wifi/d.java and reflect/android/net/wifi/d.java. The former is a local IWifiScanner.Stub: scan/start/stop/register paths do not provide result/failure callbacks; getters largely null/false, isScanning parity-obfuscated. Selected startScan/registerScanListener smali confirms no listener invocation in those methods. j1 selected SDK>=24 registration passes this local interface through servicehook.e.n with Wi-Fi b wrapper, not just the real WifiManager service. Wrapper b messenger/channel methods still need full decode and installation service-name verification; therefore no claim all scanner calls hit the empty implementation. Do not copy silent completion into guest callers that wait for callbacks. Added separate wifiscanner MISSING capability; no scanner runtime implementation. Inventory now62 reviewed-with-open-items,959 unreviewed. No App-fault resolution claimed.

### Local unbind diagnostic accounting (2026-12-13)

GuestServiceHost local unbind decremented Running.connections but omitted GuestServiceRegistry.onUnbind (remote path already included it), leaving stale diagnostic counts until destruction. Added matching registry decrement. Registry now returns to STARTED when last client leaves a started service instead of retaining BOUND; remaining clients yield BOUND. Added two-client started-service state transition unit coverage. Core unit tests/debug assembly passed offline. This changes accounting only, not service onUnbind/onRebind grouping, idle grace, exact remote token membership or original Play/XHS behavior; those remain open.

### Stop started ownership with bound clients (2026-12-13)

Local stop/stopSelf cleared Running.started but left registry.started true when bound clients kept the service alive. Added registry.onStopStarted and invoked it after accepted stop in both paths (stale startId guard remains before mutation). Registry retains BOUND clients and reports stoppable at final unbind; added state-transition test including missing entry. This repairs registry consistency, not actual new lifetime routing; Running previously already controlled destroy. Offline core tests/debug assembly passed. Full Intent-filter binding lifecycle and real App failures remain outstanding.

### Idle stop timer ownership (2026-12-13)

OpenGBox's local 20s idle timer previously removed pendingStops by component key alone. A canceled callback already dequeued and waiting on the host monitor could consume a replacement timer entry and destroy a later idle service early. Callback now verifies exact Runnable ownership and original Running identity before removal/destruction. Core unit tests/debug assembly passed; no deterministic dequeued-callback race fixture yet. This retains the existing OpenGBox grace policy (not GBox parity); Intent grouping/onRebind and real Play/XHS verification remain open.

### Network score local facade (2026-12-13)

Fully read/hash-verified client/hook/service/network_score/a.java, selected inner Stub smali confirms registerNetworkScoreCache discards registration and requestScores returns false. Active scorer getters return null, valid scorers list empty; clearScores/updateScores report true without storage or callbacks. setActiveScorer/isCallerActiveScorer depend on obfuscation parity, not a real scorer registry. Outer hook h has no semantic handlers; prior j1 selected registration uses servicehook.e.n with the local Stub behind SDK gate compat.c.l. No genuine scoring pipeline or download scheduler is present here. OpenGBox has no explicit corresponding adapter; no runtime transplantation warranted without a caller need and modern API compatibility verification. Inventory63 reviewed-with-open-items,958 unreviewed. Source-only increment, no test rerun; original App faults and full container/native audit remain open.

### Recovery system facade (2026-12-13)

Fully read/hash-verified client/hook/service/recovery/a.java and selected inner Stub smali: setupBcb/uncrypt return false, rebootRecoveryWithCommand is a no-op, clearBcb false on ordinary branch. No decryption, progress callback, reboot or real recovery-system invocation. Prior selected j1 registration installs this local interface through servicehook.e.n under compat.c.l gate. This is an old narrow IRecoverySystem facade, not guest installation-session handling; no evidence it resolves Play pending installs. No runtime transplant or device recovery call made. Inventory64 reviewed-with-open-items,957 unreviewed; native and broad compatibility audit remains open. Source-only, no tests rerun.

### Credential manager client routing (2026-12-13)

Fully read/hash-verified p000/k7.java: virtual service named credential, typed create/get/prepare/candidate/clear requests and callbacks plus cancellation transport. f chooses initialized virtual client package else initialization host package; h obtains proxy user. Failure paths send typed errors for get/create/clear/prepare/candidate before returning fallback cancellation transport. setEnabledProviders failure only logs, so its callback completion is not guaranteed. Provider queries return null/false on failure. Credential hook a.java output was truncated; selected registration tail covers create/get/prepare/provider/description handlers, not full review. This is modern android.credentials routing, distinct from AccountManager/microG WebView token exchange; no direct evidence of fixing original Google communication error. Server provider/session routing and cancellation/death remain to audit. Inventory65 reviewed-with-open-items,956 unreviewed. Source-only, no runtime/test changes.

### Virtual service connection generation and unbounded wait (2026-12-13)

Fully read/hash-verified client/h.java and client/virtualservice/c.java. h connects through ContentResolver.call(connect_provider), sends host UID/PID/package/process flags and host interface Binder, obtains server interface Binder. Main-process path links death and installs event callback; other process paths do not do so here. Prepared wait j polls q every1ms without deadline, cancellation or bounded retry; provider failure can leave it waiting forever. Do not transplant this as a robustness improvement. Connecting flag and interface are unsynchronized/nonvolatile in this class; broader call threading remains unverified.

Generic virtualservice/c caches typed service with server getPid and refreshes if cached generation differs or PID<=0. It does not test cached service Binder liveness independently. Refresh errors log and return cached/null interface; caller wrappers such as k7 handle resulting errors. PID alone can be reused and is not unique service generation. This path is container server service discovery, not guest Service bind/onRebind or credential-provider cancellation itself. No runtime change; existing OpenGBox bounded connector retained. Inventory67 reviewed-with-open-items,954 unreviewed. Original faults/full native audit remain open; source-only, no tests rerun.
### Connector disconnect during initial wait (2026-12-13)

SelfServiceConnector ignored onServiceDisconnected while initial bind waited, delaying known disconnection until timeout and potentially retaining a prior Binder value. Callback now clears result and signals initial latch; failure path unbinds. Existing connector terminal-event fixture now includes disconnected, asserting prompt completion and exactly one unbind. Core unit tests/debug/test APK builds passed; covered device installs and CrossProcIntentContractTest passed4 tests1.126s. This uses a fake Context disconnect callback, not actual Agent process death. Successful-connection lifetime ownership, callback races and per-filter guest service lifecycle remain open.

### Agent death identity guard (2026-12-13)

Broker death callbacks now capture exact Agent Binder and reject old callbacks whose slot already points to a replacement before removing cache. Reconnect clears previous recipient and unlinks it so replacement can register death. Core tests/debug build passed. This is partial: connection publication/recipient registry and watcher generations still need a coordinated atomic state model, link failure handling and real replacement/death fixture. No blocking broker-wide monitor added around connector wait. Not evidence original faults fixed.

### Atomic Agent cache bookkeeping (2026-12-13)

Grouped cache lookup/old recipient removal, connection publication, and accepted-death cache/recipient/watch snapshot under the same agents monitor. Connector wait remains outside monitor; death notifications also run outside it. Rechecks existing live Agent after waiting before publication. Core unit tests/debug assembly passed. Still incomplete: concurrent successful connector handles can remain bound; linkToDeath failure and immediate-death publication race, WATCH registration generation and per-slot connection ownership need coordinated redesign/runtime fixture. This increment does not claim a complete death protocol or original App fix.

### Reject unwatchable Agent publication (2026-12-13)

Broker now requires linkToDeath plus successful ping before publishing a new Agent; failure returns null rather than caching/returning an unobserved Binder. Registration/replacement bookkeeping stays under agents monitor; callback on Binder thread observes published pair after monitor release. Replaced stale recipient is unlinked before new registration. Core tests/debug assembly passed. No real death-during-publication fixture; connector bound-handle release, WATCH generations and same Binder synchronous fake callback behavior remain uncovered. Not proof download/auth/App workflows fixed.

### Agent connection handle release (2026-12-13)

SelfServiceConnector successful Result now implements idempotent AutoCloseable unbind. Broker owns result alongside Agent and closes it on replacement/death, failed death registration, or duplicate concurrent connection not selected for cache. Success-handle fake Context test asserts no early unbind and exactly one close across repeated calls. Core tests/debug/test builds passed; covered APK installs and CrossProcIntentContractTest passed5 tests1.059s. Other connector callers still retain old implicit lifetime; Broker teardown and real remote death coverage remain open. Result remains data class, so copied handles could duplicate release ownership (no current copy caller identified); needs review. No original App fix inferred.

### Noncopyable connection ownership (2026-12-13)

Changed SelfServiceConnector.Result from data class to ordinary class: generated copy previously created a fresh closed flag over the same release callback, allowing duplicate unbind ownership. No result-copy/destructuring caller found in inspected servicehook and contract tests. Core unit tests/debug and instrumentation APK compilation passed. Existing idempotent-close device test unchanged; no extra device run for type-only change. Broker teardown/real death and full GBox/App compatibility work remain open.

### Broker Service teardown ownership (2026-12-13)

ContainerBrokerService retains one CrossProcessBroker per Service instance and closes it onDestroy. Broker close marks closed, unlinks recipients, clears cache/watch records and closes owned connection handles outside cache lock. agentFor rejects closed state before and after connector wait, releasing a late result; WATCH checks closed while registering under same cache lock. Core unit tests/debug build passed. No real service destroy/rebind fixture; in-flight requests past entry guard and client disconnect notification during deliberate broker teardown need further verification. Whole GBox integration and original App failures remain open.

### Closed Broker Binder contract (2026-12-13)

Added device Binder.transact contract: fresh Broker ping succeeds, repeated close is safe, watcher count zero, closed ping throws expected IllegalStateException. First compile attempt incorrectly used protected onTransact; corrected to public Binder.transact and rebuilt before final run. Instrumentation passed6 tests1.115s. This uses an empty local Broker, not bound Agent teardown or remote exception transport; does not prove underlying connection cleanup under races. Debug APK installed from current prior build, test APK rebuilt. Original App faults/full audit remain open.

### Client event dispatch and diagnostic envelope (2026-12-13)

Fully read/hash-verified client/c.java, event/f.java, event/a.java. Event dispatcher posts IDs1000/1001/1002 to main, other IDs to executor created by g5.e(4); precise executor policy not inspected. Listener list is mutable ArrayList, registration permits duplicates, no locking/snapshot during dispatch. Same nonnull Bundle is passed to all listeners; exceptions isolated per listener. Event constants/envelope include package/process/PID/UID/raw identity, install URI/installer, lifecycle and java/native/anr diagnostics; numerical event semantic names are obfuscated and producers still need tracing. No evidence this dispatcher repairs guest Service binding or Google token exchange. Bundle-to-string helper casts any array to Object[], so primitive arrays fail into empty-string fallback; do not copy diagnostics blindly. No runtime transplant. Inventory70 reviewed-with-open-items,951 unreviewed; source-only, no tests rerun. Original failures/native audit remain open.
### Death notifier exception acknowledgement (2026-12-13)

DeathNotifierCalls previously swallowed reply.readException and returned transact=true even when the receiver rejected the call. Exception now reaches existing failure catch, returning false. Added local Binder exception-reply fixture plus success callback payload assertion. Core tests/debug/test builds passed, covered APK installs and IPC instrumentation7 tests1.057s passed. This validates sender acknowledgement, not callback application success (DeathNotifierBinder still catches callback errors), retries or actual process death; those remain open. Original app workflows/full audit incomplete.

### Death callback acknowledgement ordering (2026-12-13)

DeathNotifierBinder now writes success only after onDied returns; callback Exception writes failure reply instead of being silently swallowed after success. Added throwing callback fixture to existing acknowledgement test; successful callback payload assertion remains. Core tests/debug/test assembly and covered installs passed; IPC device7 tests1.127s passed. This acknowledges synchronous callback execution only; later posted ServiceConnection work and actual process death/retry semantics remain unproven. Original failures/full GBox/native integration outstanding.

### Executor policy and server event fanout (2026-12-13)

Fully read/hash-verified p000/g5.java and server/g.java. g5 global pool is core0/max10/60s/SynchronousQueue/default abort rejection; single/fixed executors use default unbounded queues, e(4) caps worker count at min(4,CPU count). Named task wrapper catches Throwable and restores thread name after catch (not a finally); factories non-daemon priority5. No general durable JobScheduler or retry mechanism here.

Server event fanout adds UUID-like event ID via utils.w.e (implementation unreviewed), uptime/wall time and shallow-copies Bundle per listener. Remote listeners are SparseArray keyed int, linkToDeath removes solely by key, so delayed death can remove replacement; registration/dispatch/death lack a shared lock. One listener exception aborts remaining fanout unlike client per-listener catch. Caller Bundle can overwrite generated metadata via putAll. Local registration lock does not cover iteration. These patterns should not replace OpenGBox Binder identity checks or ordered bind/unbind executor. No runtime transplant; selected callsite search only, not full caller review. Inventory72 reviewed-with-open-items,949 unreviewed. Source-only, no tests rerun; original workflows/native audit remain incomplete.
### PendingIntent proxy component dispatch (2026-12-13)

Fully read/hash-verified PendingServiceProxyStub, PendingReceiverProxyStub, PendingActivityProxyStub. Service serial executor decodes l1(false), starts virtual service for valid user, calls unconditional stopSelf and returns START_NOT_STICKY; invalid envelope does not stop, executor shutdown absent. Do not copy unconditional stopSelf across queued start generations.

Receiver copies incoming Intent, obtains goAsync, submits serial task but immediately finishes PendingResult before task execution completes. Task decodes l1, adapts c4 broadcast envelope, normalizes IMMUTABLE/MUTABLE flags, forwards resultCode through host PendingIntent.send; no ordered result extras/data propagation here. Must not transplant immediate finish as durable background lifetime. Sender flags and c4/l1 full semantics require coordinated routing review.

Activity finishes immediately then serially decodes l1(true), resolves virtual Activity, routes resultTo/requestCode/options and NEW_TASK based on task root. Before decode it preserves CREATE_CREDENTIAL_REQUEST, GET_CREDENTIAL_REQUEST and BEGIN_GET_CREDENTIAL_REQUEST into _vlite_fill_in_ only when no existing envelope. Important fill-in semantics for future credential integration; not evidence of microG AccountManager login repair. No runtime edits; current PendingIntentRoute still requires end-to-end comparison. Inventory75 reviewed-with-open-items,946 unreviewed; source-only no tests rerun. Original App failures/native audit remain open.
### OpenGBox PendingIntent sender/component mismatch (2026-12-13)

Inspected AmHook.interceptPendingIntentCreation: all matching guest Intent targets are replaced by SlotProcesses.componentForIndex Activity, but getIntentSender sender type remains unchanged. Thus getService/getBroadcast senders target an Activity class under service/receiver dispatch and may never reach ProxyActivity's later ContainerEngine.dispatchPendingIntent component inference. Existing background dispatcher is not proof of actual system sender delivery. Original Intent is serialized via toUri, losing nested Bundle/Parcelable/ClipData unlike typed cross-process service protocol. Calling-package rewrite scans every String matching container packages, not a signature-specific caller argument.

Required coordinated repair: preserve sender types1 broadcast/2 activity/4 service/5 foreground service, concrete manifest receiver/service proxies, typed Intent envelope and fill-in rules, stable filter identity across UPDATE_CURRENT/CANCEL_CURRENT/NO_CREATE, instance/user routing and runtime actual PendingIntent.send tests for each type. Foreground service notification deadlines and receiver goAsync completion must be handled at real entry points. GBox uses separate proxy components as reviewed above; do not substitute Activity trampoline or claim current inferred dispatcher covers this. No partial runtime mutation made in this audit; original download waiting may be affected but causal reproduction not established. Full objective remains active.
### Explicit broadcast target isolation (2026-12-13)

Inspected ContainerIntentDispatcher and GuestReceivers: manifest receiver kind dispatch went into dynamic action-only receiver registry, so an explicit manifest broadcast could invoke unrelated registered receiver objects. GuestReceivers now rejects explicit component broadcasts (requires separate manifest dispatcher) and restricts package-scoped implicit broadcasts to matching registration Context package. This stops wrong delivery, does not implement missing manifest receiver instantiation, PendingResult/goAsync, full IntentFilter type/category/data matching or actual sender component proxies. Core unit tests/debug build passed; no new device broadcast fixture. Original PendingIntent/download workflows remain incomplete.

### Full dynamic broadcast filter matching (2026-12-13)

GuestReceivers retains defensive IntentFilter copy and uses framework match(ContentResolver,Intent,true,tag) instead of action/scheme-only Spec for runtime delivery. Package/explicit component isolation retained. Added device contract for valid MIME/authority/path/category delivery, mismatched MIME/path/category/package and explicit component rejection, plus filter mutation isolation. Core tests/debug/test builds passed, covered installs and GuestReceiverContractTest1 test0.007s passed. This tests registry delivery synchronously, not real PendingIntent.send, permissions/export flags, scheduler affinity, ordered broadcast results or goAsync/manifest receiver lifecycle. Original download/auth/XHS faults remain open.

### Multiple dynamic receiver filters (2026-12-13)

GuestReceivers.register previously removed every prior registration of same receiver, dropping earlier filters unlike framework behavior. Preserve filter registrations; match delivery deduplicates receiver+Context by identity, so overlapping filters do not call same dispatcher twice; unregister still removes all receiver filters. Device test covers first/second action retention, overlapping duplicate filter single delivery, full unregister. Core tests/debug/test builds and installs passed; receiver instrumentation2 tests0.011s passed. Duplicate filter storage not compacted yet; registration permission/export flags/handler and goAsync remain open. Not proof real PendingIntent or original App fault resolution.

### Dynamic registration failure ownership (2026-12-13)

All four GuestContext.registerReceiver overloads previously inserted into local registry before framework registration; a thrown permission/flag/runtime error left phantom local delivery state. Registry publication now follows successful super.registerReceiver return, preserving sticky result. Core unit tests/debug build passed. No rejection fixture on full GuestContext yet; constructor/runtime setup, scheduler/permissions/export flags and concurrent unregister-before-publication still require coordinated registration ownership. Existing unregister exception swallowing unchanged. Original PendingIntent and App workflows remain incomplete.

### Custom broadcast bus versus Android receiver lifecycle (2026-12-13)

Fully read/hash-verified server/customservice/broadcast c/f and systemservice/broadcast/c. Custom bus stores action list+callback Binder keyed binder.hashCode, linkToDeath unregisters exact Binder; send snapshots matching action callbacks under lock then calls outside, sync or CPU-sized fixed executor. No MIME/category/path/package/permission/ordered result matching here. Binder hash collision can replace distinct callbacks; unregister loop removes while increasing index, potentially skipping shifted entries. No recipient unlink ownership stored.

Systemservice wrapper extracts only actions from IntentFilter, maps receiver to a new callback, posts onReceive to main with global initialization Context. Re-register replaces map value without unregistering old remote Binder, so earlier registration can remain leaked. No PendingResult/goAsync transfer in this bus. Do not confuse this internal SDK bus with full virtual Android manifest broadcast scheduler or transplant weaker matching over current IntentFilter.match. No runtime change; actual manifest scheduler still needs implementation/audit. Inventory78 reviewed-with-open-items,943 unreviewed; source-only no tests rerun. Original App failures/native audit remain outstanding.
### Dynamic receiver scheduler retention (2026-12-13)

GuestContext scheduler-bearing registerReceiver overloads now pass Handler into GuestReceivers; entries retain scheduler and delivery posts there instead of always using fallback main dispatcher. Core tests/debug build passed. No HandlerThread device fixture yet; overlapping registrations with differing Handler, stopped Handler rejection, unregister-after-queue and default main affinity remain to verify. Permission/export/ordered/goAsync and PendingIntent proxies still incomplete. Original App faults/full GBox audit remain open.

### Receiver queued callback ownership (2026-12-13)

Delivery Runnable now verifies exact registration Entry still exists before invoking receiver, dropping callbacks queued before unregister (including later re-registration of same object). Added actual HandlerThread affinity test and manually queued fallback test for unregister-before-run. Core tests/debug/test assembly passed; covered installs and receiver instrumentation3 tests0.023s passed. Callback already executing during unregister is not canceled, consistent with no lock held across guest code. Handler rejection/default-main, permission/export and manifest/goAsync/PendingIntent paths remain open. Original App faults and full integration incomplete.

### Broadcast typed envelope and URI adaptation (2026-12-13)

Fully read/hash-verified c4.java/context/r.java; c4 had prior selected review, inventory status derived below. Broadcast a preserves data/type/categories, rewrites explicit component to synthetic action (host mapping+guest package+class), clears data for explicit target, embeds typed original Intent plus target package/user via context/r. Allowlisted action bypass and implicit action prefix depend on context/d (selected methods only, sets not audited). No proof of user enforcement from envelope alone; consumers must validate.

c4.f merges base extras into fill-in (base wins collisions), applies guest classloader, replaces envelope extras; c4.e calls getExtras().clear on a fresh returned Bundle, which may not clear original Intent extras and needs runtime/smali verification. URI g/h handles file mapping/content proxy, data, ClipData, output/STREAM. Decompiled g ambiguous provider branch requires smali; ClipData rewrite gated on first item's changed URI, so later-only URIs may remain unadapted; mixed URI lists can truncate. c4.d considers null Intent pairs equal and normalizes package from component; not Android filterEquals. Do not blindly transplant comparison/merge/URI behavior. No runtime change; modern identifier/selector/grant and actual PendingIntent routes still required. Original faults/native audit incomplete.
### Broadcast enqueue snapshot (2026-12-13)

GuestReceivers now snapshots Intent at deliver entry and uses same snapshot for filter match and queued callback copies. Previously caller could change action/scalar extras after match but before Handler execution, producing payload inconsistent with matched filter. Added queued mutation device test covering action/string extra. Core tests/debug/test assembly and installs passed. Intent copy remains shallow for nested mutable Parcelable/Bundle/ClipData contents; deep Parcel/classloader snapshot not implemented. Actual sender proxies/manifest/goAsync and original App faults remain incomplete.

### Static receiver dispatch and download completion compatibility (2026-12-13)

Fully read/hash-verified client/receiver a,b,Application,DownloadReceiverCompat. StaticReceiverSystem registers synthetic explicit-action and rewritten manifest filters on BroadcastThread, separate BroadcastAnrThread enforces8500ms finish. Typed context/r envelope validates target package and user (0 wildcard or current user), then scheduleReceiver receives process/component/original Intent/PendingResult/splitName. Pre-modern branch tracks token->PendingResult and finishReceiver cancels timeout; modern gate uses delayed mFinished check. Timeout handler removes token map without same synchronization as other accesses, needing review; registration filter keys omit MIME/data and may collide. Process creation, actual instantiation and PendingResult transfer in client.k still need audit.

App-specific finding: OneDrive com.microsoft.skydrive on compat.c.l suppresses DOWNLOAD_COMPLETE in static receiver path. DownloadReceiverCompat clears component and rewraps DOWNLOAD_COMPLETE via utils.f.i(intent,0), preserving package when present; actual ownership/user0 implications and install callers unreviewed. Do not assume this is general Play download fix. RemoteViews helper inflates guest layout, reapplies/measures/draws Bitmap; Application receiver uses hardcoded com.vlite.unittest widget fixture and delegates t3, not proof generic widgets work. No runtime transplant. Inventory84 reviewed-with-open-items,937 unreviewed; source-only no tests. Original App faults/native audit outstanding.
### Static receiver instantiation selected client path (2026-12-13)

Selected client/k scheduleReceiver->Z0 message12->y0: packages request as PendingResult+typed Intent+component+process+splitName; Handler invokes instantiation. y0 obtains receiver-restricted Context and adjusts guest identity, chooses split ClassLoader, API28+ AppComponentFactory.instantiateReceiver (older constructor), sets receiver PendingResult, restores extras/ClassLoader/envelope and component, calls onReceive. Remaining nonnull getPendingResult after return is finished; goAsync clears field so completion stays with guest/timeout. b1 uses modern mFinished guard or token finishReceiver/t3 fallback before direct finish. Handler creation/thread provenance still needs verification; full client/k huge file not marked reviewed.

App-specific evidence: early receiver suppression logs skip GP receiver before Application.onCreate completed but package string still encrypted (do not assert decoded target); Facebook ClassNotFoundException is reported and finished instead of rethrow, other exceptions wrap RuntimeException. Candidate compatibility to integrate is factory/split loader/restricted context and exact PendingResult ownership, not blanket swallowing guest receiver errors. App factory setup/finish interception/modern timeout race need smali and runtime fixture. No runtime change or test rerun; original Play/microG/XHS faults and full objective remain open.
### Stopped receiver Handler rejection (2026-12-13)

GuestReceivers delivery now checks explicit scheduler.post return, logs rejection, returns false when no target accepted, and increments delivered count only for accepted enqueue. Added stopped HandlerThread device fixture asserting false/no callback. Core tests/debug/test builds, covered installs and receiver device5 tests0.018s passed. Fallback onMain callback still Unit-returning and cannot report enqueue rejection; accepted enqueue is not completed onReceive/goAsync acknowledgement. Manifest/PendingIntent and original App faults remain incomplete.

### Receiver metadata wire representation (2026-12-13)

Fully read/hash-verified ReceiverInfo.java: Parcelable carries framework ActivityInfo plus typed IntentFilter list, preserving ActivityInfo processName/splitName and full filters across Binder. Constructor retains references rather than defensive copy; describeContents returns0. Selected y.java producer builds from PackageParser.Activity.info and copied intents list after component/enabled-user checks, but heavily duplicated decompilation requires smali before asserting exact enabled flags/iteration behavior; full y not reviewed. OpenGBox manifest dispatcher currently reads archive component kind only, lacking filters/split-aware instantiation/PendingResult ownership. This representation supports preserving full metadata rather than inferred class-only routing. No runtime edit/test; inventory85 reviewed-with-open-items,936 unreviewed. Original faults/full integration remain open.

### Component kind cache update correctness (2026-12-13)

ContainerIntentDispatcher cached component kinds indefinitely by APK path, including parse-failure empty maps. Same-path APK replacement could leave stale routing or permanent UNKNOWN after transient read failure; unsynchronized HashMap also shared across callers. Removed cache so each classification reads current archive. This trades parse cost for correctness until package-generation-owned metadata is available; does not make archive read atomic with concurrent install and does not add split metadata/filter/manifest receiver execution. Core unit tests/debug build passed. No same-path upgrade fixture; original faults/full integration remain incomplete.

### Client PendingIntent producer and sharing URI special cases (2026-12-13)

Fully read/hash-verified utils/f.java (prior selected work producer only). d clones filter, sourceBounds/ClipData/grant flags, routes type2 Activity/type4or5 Service/other Receiver and rejects type3. MIME identity includes original type+target package+component; typed original Intent/user/flags reside in selector envelope. This provides filter identity absent from current OpenGBox Activity-only rewrite, but user is extras-only and instance cross-user identity still needs caller validation. e also stores fill-in data Uri; j applies base-over-fill extras merge. i is broadcast prefix/envelope producer, no download queue or recovery scheduler.

g/h content URI rewrite preserves system authorities, virtual provider lookup and same-package exceptions; explicit Google Photos special case forces proxy when virtual+host provider both resolve. IMAGE_CAPTURE/ClipData with SDK gate c0.l uses alternative URI proxy builder. URI grant verification/proxy authorization and ClipData first-item gating remain open; do not copy mixed-list truncation/recursive sharing behavior without tests. No runtime edits/tests; inventory86 reviewed-with-open-items,935 unreviewed. Original App workflows/native audit and coordinated PendingIntent implementation outstanding.
### Default dynamic receiver main affinity (2026-12-13)

GuestReceivers default fallback now posts to real main Looper instead of invoking inline on caller thread. Explicit custom scheduler remains preferred. Existing synchronous payload/filter tests now explicitly request inline fixture dispatcher, added default-main device test with latch/Looper identity. Core tests/debug/test assembly and installs passed. Fallback callback type still cannot report post rejection; production ContainerIntentDispatcher explicitly posts main already. No manifest/PendingResult or original App fault claim; full objective active.

### App factory Instrumentation compatibility selected path (2026-12-13)

Selected client/k O0/ensureInstrumentationThreadForAppFactoryCompat/z0: factory comes from LoadedApk.getAppFactory, service and receiver instantiation invoke a configured-package guard first. z0 repairs missing Instrumentation.mThread to real ActivityThread and walks known delegate wrappers with self-reference/depth safeguards (ordinary decompiled branch depth8); it does not replace Looper.sMainLooper. Decompiled wrapper instanceof branch appears inverted and alternate SDK54/depth101 branches are obfuscation artifacts requiring smali; cannot copy literally. Config package list producer still unreviewed.

OpenGBox InstrumentationProxy constructor already copies mThread/mInstrContext/mAppContext/mComponent from original, but service host directly constructs Service instead of guest AppComponentFactory. Need coordinated factory ownership with guest Application/LoadedApk, not an isolated receiver-only factory instance. Full client/k remains partially read. No runtime change/tests this increment; original faults/full objective active.
### Current application/factory ownership integration gap (2026-12-13)

Inspected current GuestAppInstance createApplication and InstrumentationProxy: Application is directly loader.loadClass(...).constructor.newInstance then attached, with bare Application fallback; Service directly constructed separately. No guest LoadedApk/AppComponentFactory retrieval in these inspected engine sources. Therefore GBox factory integration cannot safely be a one-line service substitution: shared per-instance factory ownership must apply Application, Activity, Service, Receiver, Provider with matching loader and manifest appComponentFactory. Fallback construction can conceal factory failures; diagnostics need preserve actual cause. Existing InstrumentationProxy copies host internal fields but delegates newApplication to base; not evidence guest factory is used.

Concrete implementation scope remains guest manifest factory metadata plus one per-instance factory, API28 gate/older constructor path, all component creation callers, split loader and meaningful custom-factory fixture. No runtime change/tests in this inspection; do not count it as factory integration or original App repair. Broad GBox/native audit remains incomplete.
### Provider duplicate initialization correction (2026-12-13)

Selected GBox client/k E0 delegates provider installation to ActivityThread with identity clear/restore; duplicated decompilation iterator ordering needs smali. Current GuestProviderHost calls ContentProvider.attachInfo then explicitly onCreate again. Framework attachInfo performs onCreate, so removed duplicate call and associated misleading false-return commentary. Provider attach exceptions still propagate through registry warmup failure; false-return retention now follows attachInfo behavior, no second override. Core tests/debug build passed. No provider call-count device fixture yet; factory/metadata ordering and original App failures remain open. Full objective active.

### Provider initOrder priority (2026-12-13)

GuestProviderHost now sorts selected-process providers by descending initOrder before registration/warmup, retaining stable order for ties. Previously archive array order alone controlled eager initialization. Lazy dependency resolution remains available after all providers registered. Core tests/debug assembly passed. No multi-provider fixture validating invocation order; archive split metadata, enabled state overrides, directBoot and factory ownership still incomplete. GBox selected E0 delegates ordered provider list to framework but producer ordering not fully traced; no claim exact GBox parity or original App fault fix.

### Provider alias recursive initialization (2026-12-13)

Registry previously created separate Entry per semicolon authority and guarded initialization by queried alias. A provider querying its own alternate alias during onCreate could enter factory a second time before instances were published. Registration now shares one Entry across aliases and ThreadLocal guard keys Entry identity, rejecting same-thread alias recursion. Core tests/debug build passed; no alias recursion device fixture yet. Concurrent creation/map access, replacement invalidation, instance/user keys and partially attached framework maps remain unresolved. No original App fix claimed; full objective active.

### Provider alias failure/retry device contract (2026-12-13)

Added registry device fixture with unique authority aliases: first factory recursively obtains alternate alias and verifies circular-dependency rejection, then throws construction failure. Repeated warmup invokes factory once per attempt and neither alias publishes an instance, proving same-thread guard cleanup/retry after exception. Test APK build/current debug install and device1 test0.006s passed. Fixture intentionally never creates actual ContentProvider; attachInfo onCreate count, successful alias publication, cross-thread creation and replacement remain untested. Unique test registry entries remain process-scoped until instrumentation process ends. Original App faults/full objective active.

### Real provider attach and alias success contract (2026-12-13)

Added actual CountingProvider fixture; registry factory calls framework attachInfo, two alias warmups return identical provider, factory count1/onCreate count1, both instanceFor entries identical. Instrumentation build/install passed, provider device2 tests0.009s passed. Confirms framework attachInfo initialization and current single-thread alias publication; does not invoke production GuestProviderHost archive enumeration/ActivityThread registration or verify cross-thread races/initOrder/factory. Prior duplicate-onCreate removal supported by framework fixture but full host lifecycle remains unverified. Original App workflows/full objective incomplete.

### Provider authority publication snapshot (2026-12-13)

Entry now retains normalized distinct authority list captured at registration. Successful factory publishes only those aliases still owned by same Entry, rather than re-reading mutable ProviderInfo.authority and overwriting replacement ownership. Core tests/debug build passed. No mutation/replacement fixture yet; current requesting caller can still receive an old result after replacement, stale existing instance invalidation and map concurrency remain unresolved. This is publication guard only, not full package update/user isolation. Original faults/full GBox integration outstanding.

### Mutable ProviderInfo authority device check (2026-12-13)

Extended successful attached-provider fixture to mutate original ProviderInfo.authority inside factory after attachInfo. Both registered aliases still publish/reuse one provider; injected unregistered authority has no instance or registry membership. Device2 tests0.007s passed after test build/current APK installs. Only publication aliases protected; Entry.info still references mutable metadata and infoOf/holder may expose changed authority. Defensive metadata snapshot and full production host path remain unresolved; do not claim full metadata isolation. Original workflows/full objective active.

### Provider metadata copy boundaries (2026-12-13)

Registry now copies ProviderInfo on registration, infoOf queries and holder construction; copies ApplicationInfo and provider metaData Bundle so common mutable metadata does not alias caller-owned objects. Factory closure still uses host's original mutable ProviderInfo for attach/fill; registered snapshot may therefore precede runtime sourceDir adjustments, requiring coordinated finalized metadata construction. Copies are not deep for arrays/nested Bundle objects or ApplicationInfo metaData. Core tests/debug build passed; no mutation device assertion for infoOf yet. This is partial metadata boundary, not full isolation/update/user lifecycle. Original App faults/full objective remain open.

### Finalized provider metadata before registration (2026-12-13)

Moved fillApplicationInfo/package assignment before registry registration so snapshot contains current runtime paths rather than pre-initialization archive metadata. Query-copy fixture now verifies original authority survives factory metadata mutation and modifying returned ProviderInfo/ApplicationInfo package fields cannot alter subsequent query. Core tests/debug/test assembly and APK installs passed. Provider production full archive/factory/ActivityThread path and callback failure handling not covered by this fixture; deep arrays/nested metadata, concurrent map lifecycle and original App faults remain outstanding.

### Current Xiaohongshu launch observation (2026-12-13 16:39 CST)

Actual probe.launch with current installed debug starts guest PID30890, widget child31214; log reaches LoginDelaySplashActivity. Main remains alive in sampled process query. System.err16:39:53 records ClassNotFoundException android.view.MiuiWindowManager LayoutParams in status-color compatibility reflection, not a new FATAL exception. Historical crash buffer latest sampled dead241f/Houdini event15:05 PID25792 predates this run. Split config APK missing dex entries appear as suppressed ClassLoader diagnostics and are not independently proof malformed splits. No UI content/gray-screen or agreement reacceptance verified; must inspect live rendering/threads and avoid attributing nonfatal OEM warning as root cause. No runtime change/test rerun, original faults/full integration active.

### Provider authority replacement invalidation (2026-12-13)

Registering an authority now invalidates cached instance for that exact alias; previously obtain returned old instance even after factory/metadata replacement. Extended device fixture replaces one alias, confirms cache cleared/new factory returned, other old alias preserved. Core tests/debug/test builds and installs passed; provider2 tests0.01s passed. This is registry cache invalidation only: retained provider transports/ActivityThread cache, shutdown, package generation semantics and concurrent old obtains remain unresolved. No package live-update or original App success claim; full objective active.

### Provider holder required fields (2026-12-13)

holderFor previously used optional field enumeration and could return ContentProviderHolder with null provider or default release semantics when hidden fields were filtered. Require provider/noReleaseNeeded lookup/set; any missing field fails existing runCatching and returns null rather than claiming usable holder. Core tests/debug assembly passed. No live holder reflection success/failure fixture; returning null currently falls back system path, diagnostics/error isolation still limited. Map generation/instance keys/full factory and original App faults remain open.

### Device ProviderHolder required-field success (2026-12-13)

Extended attached-provider fixture to call production holderFor, assert nonnull IInterface transport with live Binder and noReleaseNeeded=true. Test build/current debug+test installs passed; provider2 tests0.01s passed. Confirms reflection success on emulator API35, not denied-field fallback or actual ContentResolver query through AMS/ActivityThread/cross-process transport. Full provider lifecycle/concurrency and original App faults remain unverified; objective active.

### Provider holder and PendingResult reflection contracts (2026-12-13)

Fully read/hash-verified reflect android/app/r, content/j,c,k. GBox declares legacy IActivityManager ContentProviderHolder and modern android.app.ContentProviderHolder fields info/provider/noReleaseNeeded, legacy variant waitProcessStart; reflection declarations alone do not establish active API gates. ContentProviderNative.asInterface helper wraps Binder interface. Current OpenGBox modern holder path was device-tested API35 only; minSDK compatibility must follow actual project support rather than blindly adding unused legacy class.

Broadcast reflection helpers declare PendingResult ctor variants7/8/9 args, latter adding sendingUser and flags; result code/data/extras/abort/ordered/sticky/token/finished fields and BroadcastReceiver set/getPendingResult. These prove lifecycle metadata required for manifest proxy, not that current modern API signature matches (modern newer fields need runtime inspection). No runtime changes/tests; inventory90 reviewed-with-open-items,931 unreviewed. Full integration/original faults/native audit incomplete.
### Provider manifest metadata loading (2026-12-13)

GuestProviderHost archive enumeration requested GET_PROVIDERS only, omitting GET_META_DATA. Added metadata flag so ProviderInfo/ApplicationInfo metadata can be available for startup discovery (e.g. initialization libraries) and virtual PM queries instead of silent null metadata. Core unit tests/debug build passed. No archive fixture with provider metadata or SDK end-to-end assertion yet; split metadata/virtual PM metadata flags and factory path remain incomplete. This does not prove microG/Play/XHS failures fixed; full objective active.

### Service host metadata loading parity (2026-12-13)

GuestServiceHost archiveServices/findServiceInfo now request GET_META_DATA along with GET_SERVICES; inspected GuestPackageManager.getServiceInfo already forwards caller flags into archive query, so no virtual PM behavior change. Host now retains manifest initialization metadata in service lookup rather than omitting it. Core tests/debug build passed. Service.attach does not itself consume all ServiceInfo metadata; no specific SDK or archive metadata fixture run, not proof original failures fixed. Factory/process/instance and PendingIntent lifecycle remain incomplete; full objective active.

### Framework provider installation reflection surface (2026-12-13)

Fully read/hash-verified reflect/android/app/f.java. installProvider delegates six framework args Context,holder,ProviderInfo,noisy=false,noReleaseNeeded=true,stable=true via invokeWithException. Declares ActivityThread local provider maps, ProviderClientRecord interface+holder, legacy constructor and ProviderKey(authority,user), confirming authority alone is insufficient framework identity. Other declarations include AppBindData providers/LoadedApk and transaction/newIntent surfaces; not their lifecycle implementations. Current app/core minSdk26, so pre26 nested Holder compatibility should not be added without an applicable API26 fixture. Search for plain refContentProvider/removeContentProvider names in selected hooks found none but obfuscation means no absence claim. No runtime changes/tests; inventory91 reviewed-with-open-items,930 unreviewed. Original faults/full integration/native audit remain open.
### Native Java boundary inventory (2026-12-13)

Fully read/hash-verified jni/Native.java, not native binary implementation. Exposes path allow/deny/redirect/reverse lookup, native property allow/block/value, address block/remove, PID UID map/self file, proc maps switch, audio callbacks, bhook API and opaque feature switches. These declarations do not prove kernel identity spoofing, emulator translation support or exact hook coverage. Dynamic JNI registration and binary functions remain unreviewed.

Java redirect rules sorted longest source prefix before do_redirect, directory/file trailing slash handled separately. start IO/fingerprint flags become true even after JNI failure, preventing retry; extraction only checks length (not content hash), chooses arm64 if supported else arm32, load failure logged. Do not transplant failure masking or ARM selection onto x86/Houdini without ABI evidence. Native dependency boundary explains why Java-only replication cannot establish full parity; current native implementation requires independent symbol/registration/function analysis. No runtime change/tests. Inventory91 reviewed-with-open-items,930 unreviewed (Native.java already carried reviewed status before this full reread); binary inventory still outstanding and original faults unresolved.
### Shared guest component factory integration (2026-12-13)

Applied the previously inspected client/k.O0 AppComponentFactory boundary to the runtime: one manifest-selected factory per GuestAppInstance now instantiates Application, Activity, Service and the providers installed before Application.onCreate. API26/27 retains reflection; API28+ uses framework default when no factory declared. Factory construction errors propagate; existing Application construction fallback remains. CrossAppProviderBootstrap still has a standalone provider path, split-specific loaders, receiver dispatch and instantiateClassLoader are not covered. This is a partial integration, not full LoadedApk parity.

Device crash buffer includes XHS PID31692 at16:40:02 with SIGSEGV dead241f in libhoudini, and Play PID31239 at16:42:43 with NameNotFoundException com.android.vending from GuestContext.getApplicationInfo during account callback. Neither cause is established as fixed by this integration. Core unit tests passed; debug APK build validation recorded in execution. Source inventory unchanged; full audit and original workflow verification remain open.

### Provider bootstrap factory reuse and device contracts (2026-12-13)

GuestProviderHost now resolves its optional factory once per install, including standalone CrossAppProviderBootstrap, rather than constructing one per provider. It remains a separate factory/runtime from the owner process and does not implement cross-process provider isolation. Added GuestComponentFactoryContractTest: a stateful declared factory returns all four component types for deliberately nonexistent names, proving interception and shared instance order; original Activity/Service Intent actions reach the factory. Default factory creates actual declared classes. Initial test attempted Activity construction on instrumentation worker and failed for missing Looper; corrected to real main thread, not fake Looper. Device result OK(2 tests),0.011s; debug/test APK build passed and both installed. These contracts cover factory creation only, not component attach/lifecycle or the XHS Houdini crash. Inventory unchanged; full objective remains open.

### Application initialization failure boundary (2026-12-13)

Selected client/k lifecycle excerpts show Instrumentation.callApplicationOnCreate inside initialization error reporting, with initialization error emitted on failure; this is not evidence that silently substituting an empty Application is equivalent. OpenGBox now propagates factory Application construction failures instead of constructing a bare replacement, unwraps attachBaseContext InvocationTargetException, and propagates onCreate failures after existing diagnostic logging. GuestAppRuntime.get publishes its instance only after successful build, so failed initialization is no longer cached as successful. Existing early global state changes/provider registrations are not transactional and rollback remains incomplete. GBox's separate custom-factory fallback to system makeApplication is not implemented by this change and should not be confused with an empty Application fallback.

Core unit tests and debug APK build passed. No failing guest Application lifecycle instrumentation fixture yet; no claim original app faults are resolved. Full client/k not newly marked reviewed; source inventory unchanged. Full audit/integration objective active.

### ARM64 dynamic JNI registration recovered (2026-12-13)

Hash-verified libvlitecore64.so and bounded JNI_OnLoad using ELF size1524 (0x17f84..0x18578). Identified GetEnv/FindClass/RegisterNatives table calls and26-entry method table0xdb108; recovered all relocated name/signature/function pointer triples into native64-registration.json with reproducible hash-gated PowerShell tool. See native64-registration.md for exact evidence and limitations. Names/signatures still encoded/unresolved, initializers and actual functions not audited. No runtime changes or broad functionality claim; binary/source inventory statuses unchanged. This opens direct native function analysis rather than repeating Java declarations. Full objective remains active.

### Native registration names mapped (2026-12-13)

Decoded all26 method names by per-string XOR matching against Java declarations, with encoded terminator validation and unique-match requirement in extractor. Found start_fp/start_fp_with_arr share tail target0x1e61c with optional null/forwarded array; dont_allow_access entry is on-disk RET at0x19010; start_iobox/error share0x19014. Four Java native declarations absent from this table, not proof globally unregistered. See native64-registration.md. Full init/self-modification/function semantics remain unreviewed; no native runtime transplant made from guesses. Inventory unchanged, original failures/full objective remain open.

### JNI descriptors and short native entries (2026-12-13)

Extractor now verifies class com/vlite/sdk/jni/Native and all26 JNI descriptors byte-for-byte against Java declaration-derived types, including encoded terminators. Added exact signatures to registration JSON. Short body evidence: ishk RET; s_state forwards integer to0x24730; setHookProcMaps writes masked boolean through global pointer; setAEnable initialized branch stores normalized byte. Actual consumers, initialization and larger hook functions remain outstanding. No runtime behavior copied without implementation evidence; no app-failure claim; inventories/full objective unchanged.

### Registration decoder initializer located (2026-12-13)

Bounded full disassembly of second INIT_ARRAY target0x1b080 by ELF size3668 shows scalar/SIMD XOR decoding with keys matching previously recovered class/name/signature data, ending0x1bed0 RET. No call or conditional branch instruction in this initializer. First init target0x17d10 is RET. Other48 initializers and full symbolic write coverage unreviewed, so empty native entry runtime immutability is not established. Native function semantics/runtime integration and original workflows remain open; inventory unchanged.

### Running caller package snapshot invariant (2026-12-13)

Following observed Play NameNotFoundException from GuestContext.getApplicationInfo, inspected production GuestAppRuntime package-manager construction: it previously trusted a registry-only snapshot. Added GmsPackageState.forCaller(InstalledApp), replacing matching user/instance record with the actual running installation and inserting it when absent; runtime uses this before GuestPackageManager construction. Other instances and other packages remain in the view. This guarantees the running record for this construction path; it does not establish the exact registry race causing the historical crash or repair standalone bootstrap Contexts without a virtual PM. Cross-user lookup keys still need broader audit.

Core unit test covers empty snapshot, stale own record, own clone selection and preservation of another instance/package. Full core unit tests and debug APK build passed. No reproduction of the Play account callback crash yet and no claim Play download/login or XHS fixed. Full objective active.

### Cross-app provider virtual package context (2026-12-13)

CrossAppProviderBootstrap previously constructed GuestContext without packageManagerOverride, delegating owner package queries to host PMS where virtual packages are absent. It now supplies GuestPackageManager with forCaller(owner), owner virtualUid and per-user/instance component state directory, plus container package routing/logging. Resources still host-owned, owner Application not initialized, process filtering and true cross-process isolation remain incomplete; this is not GBox full provider parity.

Core tests/debug/test APK builds passed. Device test initially required a registry app and failed because current registry is empty; replaced with explicit synthetic virtual installation backed by target APK, distinct package name absent from PMS. Device OK(1 test),0.44s verifies GuestContext.applicationInfo package/source/virtualUid, code path and self createPackageContext with empty snapshot. It tests Context plus real GuestPackageManager, not actual provider startup or microG login. Both APKs installed. Device registry emptiness means prior installed guest assumptions cannot support current workflow claims; no original fault marked fixed. Full objective active.

### Explicit process selection for cross-app provider bootstrap (2026-12-13)

GuestProviderHost previously filtered all installations by global GuestAppRuntime.requestedProcessName. When bootstrapping microG inside a Play-owned process, that value could be com.android.vending, excluding microG main-process providers before registration. install now accepts explicit processName, defaults to existing guest runtime selection, and CrossAppProviderBootstrap supplies owner package main process. No global process name is temporarily mutated. This corrects main-process bootstrap filtering only; providers declared in owner remote processes still need authority-specific resolution/real remote hosting. It does not create GBox-equivalent process isolation.

Core unit tests/debug build passed; no production archive bootstrap fixture yet, and no real microG/Play workflow verified on current empty registry. Full objective remains active.

### Retry cross-app provider lookup after failure (2026-12-13)

CrossAppProviderBootstrap.ensure previously used attempted.add(authority) as a permanent retry gate, including unknown owners and failed installations. It now retains attempted history for diagnostics while using a separate inFlight set for reentrant call protection, removed in finally on success, early return or exception. Later package installation/transient initialization recovery can therefore retry without process restart. Existing global synchronized guest-factory lock and authority-only identity remain unresolved; no concurrency redesign claimed.

Core tests/debug APK build passed. No production failed-then-installed provider fixture run; no real login/download/XHS resolution claim. Full objective active.

### Bootstrap availability reflects successful factory creation (2026-12-13)

CrossAppProviderBootstrap.ensure formerly returned true for registered authorities even when warmup failed; ensureProvider then only peeked a null instance. It now returns cached instance success, retries registered factories through warmUp and propagates failure as false, and after archive installation checks actual instance presence. It avoids re-registering a failed existing entry, retaining its factory for retry.

Core tests/debug/test APK builds passed. Both APKs installed; GuestProviderRegistryContractTest OK(3 tests),0.013s. New test exercises production bootstrap ensure/ensureProvider against an injected registered factory: first creation throws and ensure=false/no instance, second creates, later calls reuse it, exactly2 attempts. Existing alias/attach/recursive factory tests also pass. Fixture does not exercise archive loading, real transport query, remote process or microG login. Full objective remains active.

### Provider map publication ownership (2026-12-13)

GuestProviderRegistry register/infoOf/authorities/instanceCount/clear and obtain map reads/publication now share object monitor. Guest factories remain outside that monitor. Creation rejects requested authority ownership replacement before publishing/returning old result; existing published winner is reused when concurrent creations finish. holder captures entry under monitor and checks instance/entry consistency after obtain. A later replacement can still race holder construction; no linearizable full framework lifetime claim. Concurrent duplicate factory execution remains possible and needs per-entry lifecycle coordination/main-thread scheduling, not holding global monitor around guest code.

Core tests/debug/test APK builds passed, both installed. Device GuestProviderRegistryContractTest OK(4 tests),0.013s. New test re-registers authority inside old factory, confirms old warmup fails/no publication, then new factory wins. Existing alias/attach/retry/recursion tests pass. No actual concurrent factory or process-death fixture; original workflows remain open. Full objective active.

### Device registry recovery and authoritative workflow baseline (2026-12-13)

Investigated empty runtime registry: actual apps.json was missing, apps.json.broken remained (5294 bytes, prior timestamp12:24), with7 valid records and intact APK directories. Added explicit diagnostic RegistryRecoveryTest which copies quarantine to cache, parses via production AppRegistry, validates nonempty/unique instance records and APK existence, never edits original. Device OK(1),0.035s. After successful validation, force-stopped host and used cp -n to restore apps.json without overwriting an existing file, preserving broken original. Production installedBaseManifestsAgreeWithFrameworkIdentity then passed OK(1),0.45s across restored apps. No app data or accounts cleared.

This supersedes the earlier assumption that guests were uninstalled: records had been quarantined. Root cause of initial read failure not yet established. AppRegistry catches all read errors, renames source and returns empty; per-object lock and shared tmp cross-process durability need investigation. Recovery enables real microG/Play/XHS workflow testing but does not fix those workflows. Full objective active.

### Preserve registry on read failure (2026-12-13)

AppRegistry no longer catches arbitrary read/parse failures, renames the source to .broken and returns empty. Existing files are parsed strictly (apps array and object entries required); failures propagate, preserving original file and preventing upsert/remove from writing an incomplete replacement snapshot. Missing files retain empty-new-registry behavior. This fixes a proven destructive error-handling path, not the unproven cause of the earlier quarantine. UI error presentation and multi-process writer locking/atomic replacement remain outstanding.

Core tests/debug APK build passed. Added real-file tests for truncated JSON, missing apps array, null entry and directory I/O error: list fails, mutation fails, original bytes/path remain and no .broken file is created. No fault injection on Android yet; original app workflows not declared fixed. Full objective active.

### Registry atomic replacement without destructive fallback (2026-12-13)

writeSnapshot now uses unique same-directory temp file, writes UTF8 through one output stream, requires fd.sync success and uses API26+ Files.move(ATOMIC_MOVE,REPLACE_EXISTING). Removed swallowed fsync failures, shared .tmp collision and delete-old-then-unchecked-rename fallback. Failure propagates while previous registry remains; temp cleanup in finally. Parent directory fsync/power-loss durability and read-modify-write process locking are not established; simultaneous writers can still lose updates.

Core unit tests/debug/test builds passed; both APKs installed. Device RegistryRecoveryTest OK(2),0.033s includes private cache copy of restored7-record registry: update one label through production upsert, reload preserves selected change and every other record, no temp residue. Original registry untouched by test. Does not simulate storage failure or process kill. Full objective/original app verification active.

### Registry read-modify-write lock (2026-12-13)

upsert/remove now hold stable sibling apps.json.lock via FileChannel.lock across read, mutation and atomic replacement. Canonical-path process monitor shared across AppRegistry objects prevents overlapping JVM file-lock attempts and serializes same-process writers. Readers keep atomic-file snapshot semantics. Process-lock map has no eviction (bounded expected registry paths, not a general unbounded-path cache). Allocation methods still only return candidates, not reservations across subsequent install; allocation/commit race remains.

Core tests/debug/test APK builds passed. Added40 concurrent upserts across independent registry objects/four threads; all records preserved. Both APKs installed, RegistryRecoveryTest OK(2),0.02s verifies Android file lock and atomic replacement using scratch registry. No simultaneous two-Android-process fixture or kill/fsync failure injection yet. Does not prove original login/download/XHS faults fixed; full objective active.

### Fresh XHS runtime probe after registry restoration (2026-12-13)

Actual probe.launch at17:27:51 with latest installed runtime starts main PID38029, widget child38368, top proxy Activity07. Restored apps.json remains5294 bytes. New crash at17:28:15.259 is PID38898 (uptime1s, cmdline com.xingin.xhs), dead241f/Houdini, while main38029 remains alive in subsequent ps. Thus this crash is a distinct short-lived process, not evidence main process died; its parent/fork origin still unproven. Main task wchan sampled do_epoll_wait, not proof of deadlock or healthy UI.

Diagnostic SIGQUIT sent via run-as to main38029 after crash (17:28:16.269 log) was intercepted by guest Sentry handler; no new accessible /data/anr trace and sentry-record directory empty on subsequent inspection. Do not interpret diagnostic-triggered Sentry ANR log as spontaneous ANR. No live screen/agreement verification performed. Need process creation tracing and rendered page inspection before root-cause claim. No runtime modification this increment; full objective active.

### XHS current view/render evidence and visual inspection limitation (2026-12-13)

Current main38029/widget38368 remain alive. dumpsys activity top shows resumed/not-stopped proxy Activity07, guest SwipeBackLayout with login content hierarchy (multiple visible TextViews/ImageViews, layout dimensions1080x1920). gfxinfo main38029 reports260 total frames,17 janky(6.54%), one visible ViewRootImpl. This proves view construction/frame output, not that screen pixels are correct or controls usable. No fresh lifecycle exception inferred from absent filtered tail output.

Read computer-use skill and attempted supported @oai/sky window listing through node_repl twice; both returned trusted Node process exited unexpectedly/kernel reset, before any app/window selection or UI input. No screenshot/pixel inspection or consent interaction performed. Need recover visual tooling and inspect rendering/page transition rather than declaring gray-screen fixed from hierarchy. No runtime changes this increment; full objective remains active.

### Proxy Activity consumes typed original Intent (2026-12-13)

AmHook.buildProxyIntent already writes Intent(original) in opengbox.extra.original_intent, but ProxyActivity→GuestActivityHost only passed URI, losing nested Bundle/Parcelable/ClipData on this path. Host start now accepts optional envelope, obtains guest runtime/loader first, sets envelope extras classloader, reads typed original, clones and applies resolved component, then sets original extras classloader before component factory/attach. URI remains compatibility fallback when typed original absent. Instrumentation hosted path already used typed original. This aligns with previously reviewed GBox typed wrapping boundary; PendingIntent type-specific proxies and other URI-only routes remain incomplete.

Core unit tests/debug APK build passed(1m20s). No custom guest Parcelable cross-process fixture or actual agreement transition yet; no claim XHS gray screen resolved. Full objective active.

### Reused proxy Activity unwraps onNewIntent envelope (2026-12-13)

ProxyActivity.onNewIntent previously forwarded wrapper Intent directly into GuestActivityHost.dispatchNewIntent, so guest saw host component/routing extras rather than its original launch data. dispatch now sets guest extras loader, prefers typed original, then legacy URI, then direct intent, and sets decoded extras loader before callback. It intentionally does not auto-set guest Activity.intent, matching Android onNewIntent contract. Original component is retained; no target retargeting for unsolicited envelopes. Source wrapper remains host Activity's intent for container routing.

Core tests/debug APK build passed(37s). No reused Activity cross-process Parcelable/lifecycle fixture yet, no actual XHS agreement transition verification, no broad route parity claim. PendingIntent and hosted instrumentation new-intent paths still need separate audit. Full objective active.

### Hosted instrumentation new-Intent envelope (2026-12-13)

InstrumentationProxy.callActivityOnNewIntent previously delegated wrapper unchanged. For non-host Activity with container guest routing marker, it now sets guest classloader, unwraps typed original (legacy URI fallback), sets decoded extras loader and delegates to original Instrumentation. Host pages and intents without routing markers retain direct forwarding. Activity.intent is not automatically replaced. Hidden ReferrerIntent/API-specific overload paths are not covered; dedicated reused Activity fixture remains necessary.

Core unit tests/debug APK build passed on final guarded code. No real singleTop/singleTask page reuse or custom Parcelable cross-process test, original XHS/Play/microG issues remain unverified. Full objective active.

### Hosted replacement uses guest component factory (2026-12-13)

InstrumentationProxy.newActivity replacement formerly called base.newActivity with guest loader but host-owned Instrumentation/LoadedApk factory selection. It now resolves typed original Intent (URI compatibility fallback), sets guest loader and invokes GuestAppInstance shared componentFactory.activity. Wrapper remains available to later framework identity binding. Existing failure fallback to host stub remains and needs separate lifecycle/error review. GBox application/InstrumentationProxy.newActivity itself delegates; this change addresses OpenGBox manual replacement's missing guest factory boundary rather than claiming a direct copied implementation.

Core tests/debug/test APK builds passed. Installed both APKs and reran factory contracts; those cover shared factory methods, not actual hosted newActivity/attach pipeline or custom Instrumentation delegation. Real hosted lifecycle fixture still required. Full objective/original app failures remain open.

### Shared envelope decoder and Parcel contract (2026-12-13)

Added GuestIntentEnvelope.restore used by hosted newActivity plus hosted/proxy reuse callbacks. It sets envelope loader before typed original read, retains URI/direct compatibility fallback, clones original and sets guest extras loader. Initial proxy host start and bindGuestIdentity retain their existing decode paths; not all route duplication removed. Invalid typed/URI payload errors still propagate to caller handling.

Core tests/debug/test builds passed(47s), both APKs installed. GuestIntentEnvelopeTest OK(1),0.006s serializes envelope to real Android Parcel and reconstructs it, confirms guest action, nested Bundle string and ClipData content survive and wrapper extra does not leak. No custom guest-defined Parcelable or actual cross-process Activity launch tested, so no broad lifecycle/XHS fix claim. Full objective active.

### Initial Activity routes share envelope restoration (2026-12-13)

bindGuestIdentity now uses GuestIntentEnvelope.restore instead of silently swallowing decode errors and leaving host wrapper as guest launch intent. Proxy GuestActivityHost initial start uses shared restore when envelope has typed/legacy original marker; marker-free host launcher retains component-only/explicit URI compatibility behavior. Guest resolved component applied after restore. This removes remaining independent typed decode blocks in these two lifecycle paths; URI helper remains for legacy caller API. Malformed payload now follows caller failure path rather than pretending identity binding succeeded.

Core unit tests/debug/test builds passed, APKs installed, Parcel contract rerun. This remains an in-process Parcel fixture, not hosted/proxy Activity launch integration or custom guest classloader test. Full objective and original app issues remain active.

### Custom Parcelable loader contract (2026-12-13)

GuestIntentEnvelopeTest now includes a hand-written custom Parcelable carried inside the original Intent, real Parcel serialization/reconstruction, and a tracking ClassLoader supplied to production restore. Device OK(2 tests),0.009s confirms payload value restored and custom class resolution passed through supplied loader; existing nested Bundle/ClipData test also passes. Test APK build passed and installed. This is a test-defined class via delegating loader, not a separately dex-loaded guest APK or cross-process Activity transaction, so those integration requirements remain open. No runtime change or original workflow completion claim. Full objective active.

### PendingIntent structured payload publication (2026-12-13)

Revalidated creation/dispatch gap: AmHook still targets Activity slots for all sender types; manifest Receiver dispatch incorrectly delegates explicit intent to dynamic registry. Type-specific service/broadcast proxies, PendingResult/goAsync lifecycle and sender identity remain missing. Added typed Intent(original) under shared envelope key at PendingIntent creation, enabling existing Activity receiver path to preserve complex extras instead of URI only. URI retained for old background dispatcher. This is payload publication only, not completion of PendingIntent routing.

Core tests/debug APK build passed(33s). Earlier Parcel tests validate envelope decoding but actual PendingIntent.send/update/no-create/custom guest payload tests still required. No download/login/XHS fix claim; full objective active.

### PendingIntent caller package position (2026-12-13)

AmHook no longer scans all String arguments and replaces every guest-package match during getIntentSender creation. It recognizes AOSP prefix(int type,String packageName) and rewrites only argument1; featureId/other strings remain intact. Unknown prefixes do not receive speculative caller rewriting. Prefix validation is not complete OEM signature validation; actual sender type proxies, identity preservation and send fixtures remain outstanding. Core tests/debug build passed; no actual getIntentSender binder fixture this increment. Full objective/original app issues remain open.

### Preserve PendingIntent filter identity (2026-12-13)

AmHook wrappers now use PendingIntentIdentity.wrap: cloneFilter preserves original action/data/type/categories/identifier, clears guest package restriction, replaces component with proxy, and adds deterministic category encoding guest package, instance and original component. Original payload remains in typed envelope. Distinct original components sharing a proxy and different instances no longer collapse solely because wrapper extras are excluded from filterEquals. This is OpenGBox identity representation; GBox reviewed helper uses augmented MIME identity, not this exact implementation. Sender-type proxies, mutable fill-in behavior and user key isolation remain incomplete.

Core tests/debug/test APK builds passed(23s), both installed. Device PendingIntentIdentityTest OK(1),0.006s checks actual Intent.filterEquals: changed extras keep identity; action/data/type/category/component/instance changes differ, source remains unchanged. This is filter identity validation, not actual PendingIntent equality/send/update/cancel/no-create or original workflow proof. Full objective active.

### Real system PendingIntent token identity contract (2026-12-13)

Extended PendingIntentIdentityTest to create actual immutable Activity PendingIntents through Android system with production wrap helper and unique test action. Different guest components mapped to same proxy produce distinct tokens; extras-only UPDATE_CURRENT reuses original token; NO_CREATE finds it; cancellation removes only that identity and leaves second component token available. Tokens canceled in finally; no Activity launched. Device OK(2 tests),0.012s, test build passed and test APK installed. This validates system token identity but does not execute AmHook interception, send payload delivery, CANCEL_CURRENT replacement, mutable fill-in, remote receiver/service proxies or original app workflows. Full objective active.

### Receiver component factory preparation (2026-12-13)

GuestComponentFactory now exposes receiver(loader,name,intent), API28+ delegates shared AppComponentFactory.instantiateReceiver, API26/27 uses reflection. Extended factory fixture proves Receiver is fifth creation on same stateful declared factory and receives action; default Receiver construction also tested. This prepares previously reviewed GBox receiver factory boundary but no manifest dispatch caller has been wired yet; PendingResult/goAsync/restricted Context/process routing still required.

Core tests/debug/test builds passed(31s), APKs installed; factory contracts OK(2),0.009s. No actual receiver onReceive or PendingIntent broadcast send verified. Full objective and original failures remain active.

### PendingIntent wrapper flags and ClipData (2026-12-13)

Re-read selected client/k receiver lifecycle: installs PendingResult, calls receiver with restricted Context, only completes synchronously if receiver still owns PendingResult after onReceive; goAsync clears ownership. Current manifest host/proxies remain missing. Separately fixed PendingIntentIdentity cloneFilter omission: wrapper now copies original flags and ClipData, matching previously reviewed GBox helper grant/payload boundary. No claim URI grants actually transferred: original virtual content authority may still require provider routing/export checks.

Core tests/debug/test builds passed(12s), both APKs installed. Identity contract now asserts grant-read flag and ClipData URI retained, alongside system token tests. No real ContentResolver read as recipient or async receiver fixture; full objective/original workflows remain active.

### Native proc maps consumers and symbol inventory correction (2026-12-13)

Resolved setHookProcMaps GOT0xdaf08 to global0x1450f8 and located three direct reads0x59f40,0x5b190,0x5edfc in core disassembly, last feeding zero comparison. Actual surrounding filtering semantics still unresolved. Corrected early informal only-JNI_OnLoad-export assumption: dynamic ELF includes startIOHook0x44ff8,size4720 and ByteHook/bh_* exports. See native64-registration.md. No runtime changes, no app fix claim; inventories unchanged and full objective active.

### GBox startIOHook seccomp boundary (2026-12-13)

Identified significant architecture difference in bounded startIOHook: prctl(PR_SET_NO_NEW_PRIVS,1) then AArch64 seccomp syscall277 with SET_MODE_FILTER1 and TSYNC1, sock_fprog-shaped stack args; constants verified against bundled NDK headers. Return0/negative errno path visible. Exact BPF/handler coverage and successful runtime installation unproven. OpenGBox own native code uses inline/PLT hooks, no equivalent seccomp implementation located. See native64-registration.md. This changes next analysis from symbol-list parity to decoding syscall filter/handler; no speculative native transplant or app-fix claim. Binary remains unreviewed overall, full objective active.

### Native alternate-stack syscall trampoline (2026-12-13)

Inspected set_freesyscall stores two input values at0xe2280/0xe2288 and returns0; semantic role still unresolved. Inspected exported jmp_syscall_handler_with_stack0xb0b44 switches sp to x2, calls0x6ddec and restores original stack/frame. Signal registration/caller ABI and exact seccomp handler relationship not yet established. No runtime change or unsupported transplant. See native64-registration.md; inventories/original faults/full objective remain open.

### Original package restriction participates in pending identity (2026-12-13)

PendingIntentIdentity must clear original package to route host proxy, but Intent.filterEquals includes package even with explicit component. Identity category now also includes original package value, preventing a restricted and unrestricted original request from collapsing after proxy replacement. Device filter contract includes this distinction; system token tests rerun. Core tests/debug/test builds passed(50s), APKs installed. This does not address remaining sender-type/user routing or mutable fill-in semantics. Full objective/original failures active.
