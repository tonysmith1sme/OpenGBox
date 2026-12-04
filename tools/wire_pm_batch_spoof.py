import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\gms\compat\GuestPackageManager.java'
s = io.open(P, encoding='utf-8').read()

# 1) 加批量替换工具
anchor = '''    /** 每包缓存一个伪造的 SigningInfo，避免每次查询都重新反射构造。 */'''
helper = '''    /**
     * 批量结果统一过一遍：签名换成伪装值、uid 换成伪值。
     *
     * 应用一次性拉全部包信息（`getInstalledPackages` 之类）时，如果只处理
     * 单个查询路径，这里就会漏出真实签名。
     */
    private void spoofList(java.util.List list, int flags) {
        if (!spoofSignatures || list == null) return;
        for (Object item : list) {
            try {
                if (item instanceof PackageInfo) {
                    withSpoofedSignatures((PackageInfo) item, flags);
                } else if (item instanceof android.content.pm.ApplicationInfo) {
                    withFakeUid((android.content.pm.ApplicationInfo) item);
                }
            } catch (Throwable ignored) {
                // 单条失败不该影响整批
            }
        }
    }

''' + anchor
assert anchor in s
s = s.replace(anchor, helper, 1)

# 2) getInstalledApplications
old1 = '''    public java.util.List getInstalledApplications(int p0) {
        return GmsResolver.getInstalledApplications(base, state, p0);
    }'''
new1 = '''    public java.util.List getInstalledApplications(int p0) {
        java.util.List list = GmsResolver.getInstalledApplications(base, state, p0);
        spoofList(list, p0);
        return list;
    }'''
assert old1 in s
s = s.replace(old1, new1, 1)

# 3) getInstalledPackages
old2 = '''    public java.util.List getInstalledPackages(int p0) {
        return GmsResolver.getInstalledPackages(base, state, p0);
    }'''
new2 = '''    public java.util.List getInstalledPackages(int p0) {
        java.util.List list = GmsResolver.getInstalledPackages(base, state, p0);
        spoofList(list, p0);
        return list;
    }'''
assert old2 in s
s = s.replace(old2, new2, 1)

# 4) getPackagesHoldingPermissions
old3 = '''    public java.util.List getPackagesHoldingPermissions(java.lang.String[] p0, int p1) {
        return base.getPackagesHoldingPermissions(p0, p1);
    }'''
new3 = '''    public java.util.List getPackagesHoldingPermissions(java.lang.String[] p0, int p1) {
        java.util.List list;
        try {
            list = base.getPackagesHoldingPermissions(p0, p1);
        } catch (Throwable t) {
            return new java.util.ArrayList();
        }
        spoofList(list, p1);
        return list;
    }'''
assert old3 in s
s = s.replace(old3, new3, 1)

# 5) getPreferredPackages
old4 = '''    public java.util.List getPreferredPackages(int p0) {
        return base.getPreferredPackages(p0);
    }'''
new4 = '''    public java.util.List getPreferredPackages(int p0) {
        java.util.List list;
        try {
            list = base.getPreferredPackages(p0);
        } catch (Throwable t) {
            return new java.util.ArrayList();
        }
        spoofList(list, p0);
        return list;
    }'''
assert old4 in s
s = s.replace(old4, new4, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestPackageManager: 批量查询已过伪装层')
