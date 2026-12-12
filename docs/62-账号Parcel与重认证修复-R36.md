# R36：账号 Parcel 与重认证修复

对照 GBox 的 `server/virtualservice/accounts/h.java` Binder 分发以及 microG 上游 `LoginActivity.saveAccount`、重认证删除回调，继续修复账号协议。

- 使用 `Account.CREATOR` 读取完整 Account；原实现只读取 name/type，未消费完整 Parcelable，后续 tokenType 等字段可能错位。
- 账号数据读写改为依 AIDL 顺序读取 password、tokenType、token、userData 和 Bundle，保留 null，不再从所有字符串中猜参数。
- 接管 `addAccountExplicitlyWithVisibility`，保存初始 Bundle 与可见性映射。
- 接管 `removeAccountAsUser`，从容器账号存储删除后通过 IAccountManagerResponse 返回 booleanResult。microG 重认证等待此回调后才保存新账号。
- 账号处理异常返回明确异常 Parcel，不再透传真实系统账号服务，避免部分回包污染和写入宿主账号服务。
- 退出登录只执行一次容器删除，取消第二次 AccountManager 删除，避免重新登录时的重复删除竞争。
- 添加真实 Parcel 设备回归，覆盖主令牌、SID、初始化 Bundle、空值和 visibility Map。

当前仍未实现完整 authenticator 会话转发和所有 scope 的静默 token 刷新；不把本轮修改当作 Play 安装问题已解决。真实 Google 登录需要用户在设备输入凭据，不能用隔离存储测试代替。

验证：核心单元测试通过；调试包和设备测试包构建成功；5 项隔离账号设备测试通过（包含新增的 2 项真实 Parcel 测试）。新版已覆盖安装到 emulator-5554，未清除真实账号数据，等待用户完成真实 Google 登录重试。

## 真实重试：最后等待页不关闭

用户完成登录后停在“您的设备正在与 Google 联系以将您的信息存入账号”。设备日志确认本次 addAccountExplicitly=true，随后可查询到 1 个 Google 账号。通过 JDWP 仅检查 LoginActivity 的状态字段：state=1、isReAuth=false、mFinished=true、mDestroyed=false；线程快照中无正在执行的登录 HTTP 请求。

直接缺陷是嵌入式 GuestActivityHost 只在宿主 onResume 时检查 guest.isFinishing。microG 的异步回调在宿主保持 resumed 时调用 finishAndRemoveTask，guest 已结束但代理页仍显示最后画面。

修复：ProxyActivity 在 resumed 期间每 200ms 检查 guest 结束状态并关闭真实代理页；pause/destroy 移除检查。该修复只跟随 guest 的真实结束标记，不用计时器猜登录成功，也不伪造认证结果。真实 token 可用性仍需通过后续商店请求验证。
