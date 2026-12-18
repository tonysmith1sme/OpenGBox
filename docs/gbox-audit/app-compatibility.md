# 宿主和预置包的兼容逻辑审查

基于 GBox 1.8.4.02 的本机 APK。表格中的代码位置用于复核观察，应用名或预置包的存在不能证明适配已生效。

## 五个 APK 的范围

| 包 | DEX | 类定义 | 清单组件 | 用途线索 |
| --- | ---: | ---: | ---: | --- |
| com.gbox.android | 6 | 37,497 | 1,378 | 容器 SDK、界面、启动和安装控制 |
| com.google.android.gms | 6 | 40,608 | 219 | GMS 服务 |
| com.android.vending.mgc | 1 | 4,133 | 23 | 商店伴侣 |
| com.gbox.android.helper | 13 | 7,293 | 5 | 浏览器、Intent 中转及界面辅助 |
| com.android.vending | 6 | 41,687 | 281 | Play 商店 40.0.13 |

[组件清单](apk-components.json)来自本机 aapt2 直接解析。脚本先核对主包 SHA-256，再逐一核对内嵌 APK 字节。组件数含别名，类定义数含第三方库。进程汇总将进程名末尾的数字归为一组。完整类定义和业务逻辑的手工审计仍在进行。

## 已核对的应用流程

| 触发点 | GBox 观察 | 对 OpenGBox 的影响 |
| --- | --- | --- |
| 启动应用 | `android/activities/LaunchAppActivity.java:561–595` 先检查环境。YouTube 进入 `compact.k.b`，Play 进入 `compact.d.d0` | 不能把所有普通应用都绑定到商店或 Google 服务预热 |
| YouTube、Play 冷启动 | SIMPLE 的 `android/compact/k.java:49–111` 和 `android/compact/d.java:275–343` 先判断条件，再循环检查服务初始化文件。两个循环的间隔均为 200 毫秒，上限 150 次。Play 还区分账户状态 | 这是有条件的等待，上限约 30 秒。尚未在 OpenGBox 插入固定等待。只观察初始化条件，不读取用户凭据 |
| 商店下载状态 | 内嵌 Play 的清单分别声明 DownloadServiceReceiver 和 DownloadServiceBackgroundReceiver，WAKING 动作有普通和 BACKGROUND 两种。两者均未导出，后者指定 :background 进程 | 包内广播需要保留动作、所属实例和目标，不能无条件重写成另一种广播。模拟器上已用 GuestPlayManifestTest 只读核对两条声明及所属进程。实际下载安装仍需验证 |
| 通信应用 | `android/compact/j.java:43–82` 根据 WhatsApp 的不同 Activity 区分流程。`android/utils/j.java` 也出现了分享用包名 | 包名与页面名引用不等于后台消息已可用。本机没有完成这些应用的登录或消息测试 |
| 安装与更新 | `android/components/f.java:17,159–221,1088–1122` 和 `android/model/GpUpdateInfo.java:7–14` 按版本、来源、是否已安装和目标区分决策。存在从配置获取规则的路径 | [内置表](install-rule-index.tsv)的 47 个包都是阈值 0、类型 2。该分支要求目标版本高于阈值、已有安装且来源标记为 false。仅有包名无法确定最终决策，未对 OpenGBox 用户自动禁用这些包的更新 |

## 通知和应用内操作

对照 `com/vlite/sdk/p000` 下的本地反编译结果，`z7.java:17–37`、`r1.java:8–71` 和 `s3.java:30–65` 依次处理渠道、标准布局、紧凑与展开布局。`r5.java:17–51` 在没有渠道时创建静音渠道，对应用资源中的声音另行处理。`s1.java:44–95,103–153,204–269` 涉及消息历史、附件地址、头像、图标和资源替换。`x.java:165–205`、`q1.java:45–61,85–146` 则展示了自定义布局转位图及按矩形重叠面积分配点击操作的路径。

| 应用场景 | OpenGBox 已验证的行为 | 未覆盖的部分 |
| --- | --- | --- |
| 聊天应用 | 测试通知实际触发回复和清除回调，保留群聊标题、文字记录、可见性及操作的身份验证标志。测试确认重建后的消息不带分身私有附件地址 | 真实推送、气泡、附件、系统锁屏交互 |
| 下载、导航等常驻通知 | 标准宿主布局保留百分比和不定进度，缺少原布局资源时仍能构建。通知编号与原标签按用户和实例区分 | 自定义布局的像素和点击区域、资源铃声、厂商桌面展示 |
| 地图与语音 | `x.java:202–205` 存在地图空视图判断。`c0.java:373–386` 在语音识别解析未命中时记录日志，随后返回原解析结果 | 仅有判断和日志不足以证实地图兼容修复，尚未在地图实包中测试 |

`GuestNotificationTest` 使用模拟器上的合成通知和真实 PendingIntent，覆盖带 Binder 对象的 Parcel、两种取消参数顺序、成组渠道、内容回退及输入框。测试没有向系统通知栏发消息，也没有读取用户通知。这些测试不能证明所有 Android 版本的系统服务都已经成功接线。

## 未指定包名的请求和分享

对照 `context/systemservice/q.java:225–238`、`server/virtualservice/pm/o.java:6072–6088` 和 `proxy/ResolverActivity.java:551–558,615–629`，分别核对按类型查询、接口声明及系统和容器候选的合并。OpenGBox 从调用方可见的安装中选择每个包的一份登记，避免恢复同名设备应用的旧分包。保留系统默认处理方。没有系统处理方且只有本应用的一个匹配页面时，支持不指定包名的应用内跳转。

在 `d31d817` 对应实现中，明确要求显示选择页的文本分享和网页链接可列出容器目标，并保留“其他应用”入口。支持排除指定组件。测试通过应用上下文和页面发起，选中合成目标或取消。转交前再次检查安装标识和可见性。复杂的初始候选、选择回调以及未知选择器参数交给 Android 处理。测试没有向真实社交应用发送内容。

`tools/verify_guest_apps.ps1` 需在调试宿主及测试 APK 安装之后运行。它会重启仪器测试的宿主进程。下表为三款实际安装的只读结果，数字表示匹配的页面数。自查和模拟外部包查询在此组请求中一致。探针请求使用 text/plain、image/jpeg 及测试链接，未访问网络。

| 包 | 启动 | 文字 | 单图 | 多图 | market 链接 | Play 网页 | 小红书网页 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 小红书 | 1 | 1 | 1 | 1 | 0 | 0 | 1 |
| 反物质维度 | 1 | 0 | 0 | 0 | 0 | 0 | 0 |
| Google Play | 1 | 0 | 0 | 0 | 1 | 1 | 0 |

## 单图与多图

对照 `proxy/ShareForwardActivity.java:8–25,33–56` 的读写标志与逐项检查，OpenGBox 只在应用主动打开选择器且已有 Android 读取授权时，列出接收图片的容器应用。支持 `ACTION_SEND` 和 `ACTION_SEND_MULTIPLE`。单次限制为 1 到 32 个 content URI。若同时存在 ClipData，数量、顺序和 URI 必须与附件一致。写入、持久化、前缀授权和不支持的请求保留系统路径。展示时不打开内容，点击前重查授权、安装标识和可见性。宿主内分身共享 Android UID，无法据此推断独立的系统授权边界。

模拟器的独立测试 APK 仅为同签名调试宿主生成两张 2×2 的纯色图并发放只读授权。合成接收页核对蓝、绿色像素、顺序、原始 Parcelable、读取标志及临时分身目录。选择前撤销后不投递。分组 10 项还包含文本、取消、隐藏 URI、夹带写权限和未获授权的附件。运行后撤销授权并移除测试图。未打开相册、向外发送或调用实际小红书分享页面。

## 批量撤销通知

`server/virtualservice/notification/b.java:295–314,337–356` 按包维护通知地址，按用户筛选后对每个标签和编号分别撤销。OpenGBox 在宿主私有数据库中登记标签、编号、安装、前台服务标记和发布序号。避免为了撤销而读取设备通知、持久化通知正文或调用宿主的全局清除。旧版本尚未登记的通知需要单独撤销。用户自行划掉通知后地址可能保留到下一次撤销或卸载。

使用临时数据库及合成回调复核同编号不同标签、分身隔离、保留服务通知、重试撤销和撤销期间替换内容。测试未操作真实通知栏。

## 复核命令

[宿主与 Helper 文件索引](app-source-index.tsv)覆盖主包 com/gbox 的 1,299 个文件和 Helper 的 com/gbox、com/vmos 共 86 个文件。SDK 另有 [1,021 个文件](source-inventory.json)。[包名扫描范围](package-scan.tsv)和[代码引用](package-references.tsv)区分常量声明、精确字符串、符号引用及带包名前缀的限定名，保留可跳转的源文件和行号。注释、反编译结果、资源、运行时下载的配置和反射均可能造成误差。没有匹配的包仍可能受通用逻辑影响。

在仓库根目录执行以下命令，要求 Node、Python、Android Build Tools 36.0.0 以及原先的 JADX 和 apktool 输出。

```powershell
py tools/audit/index_apks.py --check
node tools/audit/index_app_sources.cjs --check
node tools/audit/index_jadx_gaps.cjs --app --check --recovered
node tools/audit/index_binder_contracts.cjs --check
node tools/audit/index_jadx_gaps.cjs --check --recovered
```

去掉前两个命令的 `--check` 会重新生成对应的清单。补充方法输出仅保存在本机，生成过程见[反编译说明](decompilation.md)。

## 应用资源和语言

GBox 的 `server/virtualservice/am/r.java:8–39,64–135` 按包缓存资源和主题属性。配置变化或指定包失效时清理相应项。`utils/y.java:7–42` 读取包的语言偏好，在配置副本上设置语言和文字方向。尚未逐项核对主题属性数组、配置掩码和厂商主题行为。

OpenGBox 通过当前安装记录打开主包和分包的资源，区分安装标识、文件版本、显示配置和语言。专用测试 APK 只装入容器，使用两种颜色区分应用和页面的图标。旧实现返回图标编号 0。修复后可从包名、页面、Intent 和 ApplicationInfo 加载图标、横幅、标志及 XML。调用方改写 sourceDir 后依然读取登记的资源。切换英语和法语时，同一个 PackageManager 能读到新标签，之前的资源对象保留英文，宿主语言不变。
