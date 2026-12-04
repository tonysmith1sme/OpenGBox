import io, sys

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\gms\compat\GuestPackageManager.java'
s = io.open(p, encoding='utf-8').read()

# 1) 组件启用状态：改为「进程内覆盖表 + 缺省 DEFAULT」
old_get = '''    @Override
    public int getComponentEnabledSetting(android.content.ComponentName p0) {
        // 同上
        return android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }'''
new_get = '''    /** 组件启用状态覆盖表：key = "包名/类名"。语义等同系统的 PackageManagerService 内存态。 */
    private static final java.util.Map<java.lang.String, java.lang.Integer> COMPONENT_STATE =
            new java.util.concurrent.ConcurrentHashMap<java.lang.String, java.lang.Integer>();

    private static java.lang.String stateKey(android.content.ComponentName c) {
        return c.getPackageName() + "/" + c.getClassName();
    }

    @Override
    public int getComponentEnabledSetting(android.content.ComponentName p0) {
        // 语义必须和系统一致：从没被 set 过就是 DEFAULT（按 manifest 声明），
        // 不能恒返回 ENABLED —— Vending 的 MainActivity 正是用
        // `state == ENABLED` 判断"工作资料商店是否启用"，恒 ENABLED 会让它
        // 进 WorkAppsActivity，而 WorkAppsActivity 发现没有 work 账号又跳回
        // MainActivity，形成两个 Activity 互跳的死循环。
        if (p0 == null) {
            return android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
        }
        java.lang.Integer v = COMPONENT_STATE.get(stateKey(p0));
        return v == null
                ? android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                : v.intValue();
    }'''
assert old_get in s, 'getComponentEnabledSetting 未找到'
s = s.replace(old_get, new_get, 1)

# 2) setComponentEnabledSetting：记录到覆盖表（不再直接丢弃）
old_set = '''    @Override
    public void setComponentEnabledSetting(android.content.ComponentName p0, int p1, int p2) {
        // guest 包未安装，转发给系统必抛 RemoteException（实测中断 guest onCreate），直接吞掉
        return;    }'''
new_set = '''    @Override
    public void setComponentEnabledSetting(android.content.ComponentName p0, int p1, int p2) {
        // guest 包未安装，转发给系统必抛 RemoteException（实测中断 guest onCreate），
        // 因此只记在容器自己的覆盖表里，让后续 getComponentEnabledSetting 读得到。
        if (p0 != null) {
            COMPONENT_STATE.put(stateKey(p0), java.lang.Integer.valueOf(p1));
        }
    }'''
assert old_set in s, 'setComponentEnabledSetting 未找到'
s = s.replace(old_set, new_set, 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('patched')
