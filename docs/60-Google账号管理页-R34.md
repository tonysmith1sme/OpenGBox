# R34 · Google 账号管理页（照 GBox 抄）

目标：设置里的「Google 账号」不再是一个只能看一行的对话框，而是像 GBox 那样**一页账号管理**：
列出容器里所有 `com.google` 账号、随时登录新账号、随时删一个或批量删多个。

## 一、GBox 原貌（反编译 1.8.4.02）

```
com.gbox.android.activities.GoogleAccountManagerActivity        账号管理页（Activity）
  └ GoogleAccountManagerActivity$GoogleAccountsAdapter          列表适配器
com.gbox.android.viewmodels.GoogleAccountsViewModel             数据：AccountManager 查询 + 监听变化
com.gbox.android.databinding.ActivityGoogleAccountsManagerBinding
com.gbox.android.databinding.ItemGoogleAccountsManagerBinding
res/layout/activity_google_accounts_manager.xml                 列表 + 底部整宽按钮
res/layout/item_google_accounts_manager.xml                     单行卡片
strings: my_google_account=My Google Account
         add_account=Add account
         google_accounts_not_found=No G accounts found yet
```

页面骨架（`activity_google_accounts_manager.xml`）：

| 位置 | 控件 | 说明 |
|---|---|---|
| 顶部 | `ToolbarKit` | 标题 `My Google Account` |
| 中间 | `RecyclerView account_list` | 账号卡片列表，左右各 16dp 边距 |
| 中间 | `NestedScrollView empty` | 列表为空时显示 `No G accounts found yet` |
| 底部 | `TextView add_account` | 整宽按钮 `Add account`（`update_app_btn` 背景） |

单行卡片（`item_google_accounts_manager.xml`）：左边 32dp Google 图标 → 账号名（单行）→
`current_account` 勾 → 右边 32dp 退出图标。**没有多选框**——GBox 的删除是“一行一个退出按钮”。

数据侧（`GoogleAccountsViewModel`）：

- `getAccountsByType("com.google")` 拿列表，每项 `AccountsData(isCurrentAccount, name, type, icon, account)`；
- 构造时 `addOnAccountsUpdatedListener(..., true)` —— 账号变了列表自动刷新；
- `k()` 里决定谁是“当前账号”：拿 `compact.d.p()` 返回的名字去比，**一个都命不中时把第一个标记为当前**
  （`AccountsData.m(true)`），所以页面上永远有一个勾。

结论：**GBox 自己不存账号**，它只是 microG 的账号列表的一层 UI。添加 = 拉起 microG 登录，
删除 = 走容器 AccountManager 的 `removeAccountExplicitly`。

## 二、OpenGBox 的落地

| 文件 | 职责 |
|---|---|
| `core/account/GoogleAccountCenter.kt` | 账号状态推导（是否有 googleplay token / 是否过期 / 谁是当前账号）、摘要行、批量退出、拉起 microG 登录 |
| `ui/settings/GoogleAccountsScreen.kt` | 二级页：顶栏「我的 Google 账号」、账号卡片列表、空态、底部「添加账号」、多选批量删除、删除确认框 |
| `ui/settings/SettingsScreen.kt` | 根页面「Google 账号」一行改成 `page = 3` 跳转，删掉原来的 `AlertDialog` |

与 GBox 的对应关系：

| GBox | OpenGBox |
|---|---|
| `My Google Account` 标题 | 「我的 Google 账号」 |
| `Add account` 底部按钮 | 「添加账号」→ `ProxyActivity` + `com.google.android.gms/org.microg.gms.auth.login.LoginActivity` |
| 行内 `logout_account` 图标 | 行内「退出登录」图标 + 确认框（单删） |
| `current_account` 勾 | 「当前使用」勾（有可用 googleplay token 的第一个账号；都不行时取第一个，和 GBox 一致） |
| `No G accounts found yet` | 「还没有添加 Google 账号」空态 |
| `%d accounts not signed in` | 行内状态文字：「已登录 · 当前使用 / 已登录 / 未授权 Play，点此退出后重新登录 / 登录已过期，点此退出后重新登录」 |

多出来的两点（不改变语义）：

1. **多选**：长按任意一行或点右上角「编辑」进入多选，支持「全选 / 取消全选」和「删除所选（N）」，
   批量删除共用一个确认框（列出将被删除的账号名）。
2. **点账号 = 退出并重新登录**：点整行弹出提示框，确认后先 `logout`（清掉容器镜像）再拉起登录页。

### 为什么没有“重新登录”按钮

曾经给每行加过一个刷新图标，直接拉起 microG 登录页。实测这条路走不通：账号还在容器里时，
Google 的登录页输入邮箱后会直接回「**此账号已在您的设备上**」，连密码框都不给。
所以入口只能是“先退出、再登录”：

```
点账号 → 【这个账号需要重新登录】对话框
        └ 确认「退出并重新登录」
            ① AccountServiceInjector / ContainerAccounts 删掉该账号（Play Store 立刻变成未登录）
            ② 拉起 com.google.android.gms/org.microg.gms.auth.login.LoginActivity
            ③ 登录页 → 输入邮箱（不再报“已在您的设备上”）→ 输入密码 → 账号重新写回容器
```

顺序不能反：账号未删时第 ③ 步一定被拒。

账号真源仍是 microG：`AccountServiceInjector` 把 microG 的写入抄进 `ContainerAccounts`，
Play Store 又从容器 AccountManager 读这份镜像。所以本页读写的是同一份数据，
Play Store 看到的账号与这里**永远一致**。

## 三、验证

| 场景 | 结果 | 证据 |
|---|---|---|
| 账号页渲染（1 个账号） | 邮箱单行完整显示、状态一行、当前账号勾 + 刷新/退出图标、底部「添加账号」 | `.verify/s22.png` |
| 多账号列表（注入 2 个 fixture 账号） | 3 行卡片，仅当前账号打勾 | `.verify/s23.png` |
| 编辑模式多选 | 行首出现勾选框，底部变成「全选 / 删除所选（N）」 | `.verify/s24.png` |
| 批量删除 | 「删除所选（2）」→ 确认框「删除 2 个账号？」→ 删除后只剩真实账号，`accounts.json` 同步只剩 1 条 | 同轮日志 |
| 单删 | 行内退出图标 → 「退出这个账号？」→ 删除后 `accounts.json` 只剩真实账号 | 同轮日志 |
| 空态 | 移走 `accounts.json` 后进入页面显示「还没有添加 Google 账号」，此时右上角「编辑」隐藏 | `.verify/s29.png` |
| 添加账号 | 拉起容器内 microG 的确认页 →「请稍等… 您设备上的某个应用正尝试登录一个 Google 账号」 | `.verify/s30.png` |
| 继续登录 | 点确认页「登录」后 WebView 打开真正的 Google 登录页（邮箱输入 + 下一步） | `.verify/s34.png` |
| 点账号 → 提示框 | 「这个账号需要重新登录」+ 说明「此账号已在您的设备上」的原因 + 「退出并重新登录 / 取消」 | `.verify/s41.png` |
| 退出并重新登录 | 确认后 `accounts.json` 立刻清空、microG 确认页自动拉起 | `.verify/s42.png` |
| 退出后的邮箱输入 | 输入原邮箱不再报“此账号已在您的设备上”，直接进入「欢迎 / 输入您的密码」 | `.verify/s43.png` `.verify/s44.png` `.verify/s48.png` |

补充：容器窗口是 1080x1848、宿主是 1080x1920，**点 guest 按钮要 +72px 的 y 偏移**，
否则会打在文字区（`TOUCH ... handled=false`）。这条对以后所有容器内自动化都适用。

## 四、已知差异 / 后续

1. 删除只清容器镜像（`accounts.json`）。microG 自己的账号数据库仍在，
   所以重新「添加账号」时 microG 可能认为已登录、直接免密续期——与 GBox 的差异点，
   但对外表现（Play Store 看不到该账号）是一致的。
2. token 过期后本页显示「登录已过期，需要重新登录」，`AccountServiceInjector` 会返回
   `KEY_INTENT` 让 Play Store 重新走授权，而不再把死 token 递过去。
3. 「当前使用」目前是推导值（第一个有可用 token 的账号），GBox 是从它自己的 prefs 里存的。
   等需要在多个已登录账号之间**手动切换** Play Store 身份时，再把选择持久化。
