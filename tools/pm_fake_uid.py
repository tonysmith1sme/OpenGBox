import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\gms\compat\GuestPackageManager.java'
s = io.open(P, encoding='utf-8').read()

# ---------- 1) 构造：新增 fakeUid ----------
old = '''    private final PackageManager base;
    private final GmsPackageState state;

    public GuestPackageManager(PackageManager base, GmsPackageState state) {
        this.base = base;
        this.state = state;
    }'''
new = '''    private final PackageManager base;
    private final GmsPackageState state;

    /**
     * 本容器实例对外暴露的 uid；-1 表示不伪造。
     *
     * native 侧的 getuid() hook 在 arm 真机上才是完整方案；这里补的是**数据面**：
     * 应用读 {@code getApplicationInfo().uid} / {@code getPackageInfo().applicationInfo.uid}
     * 时也应当看到一个"属于自己"的 uid，而不是宿主的。
     */
    private final int fakeUid;

    public GuestPackageManager(PackageManager base, GmsPackageState state) {
        this(base, state, -1);
    }

    public GuestPackageManager(PackageManager base, GmsPackageState state, int fakeUid) {
        this.base = base;
        this.state = state;
        this.fakeUid = fakeUid;
    }

    /** 把结果里的 uid 换成伪值（-1 时原样返回）。 */
    private ApplicationInfo withFakeUid(ApplicationInfo info) {
        if (info != null && fakeUid >= 0) {
            info.uid = fakeUid;
        }
        return info;
    }

    private PackageInfo withFakeUid(PackageInfo info) {
        if (info != null && fakeUid >= 0) {
            if (info.applicationInfo != null) {
                info.applicationInfo.uid = fakeUid;
            }
        }
        return info;
    }'''
assert old in s, '构造器未找到'
s = s.replace(old, new, 1)

# ---------- 2) getApplicationInfo 改写 uid ----------
old2 = '''    public android.content.pm.ApplicationInfo getApplicationInfo(java.lang.String p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return GmsResolver.getApplicationInfo(base, state, p0, p1);
    }'''
new2 = '''    public android.content.pm.ApplicationInfo getApplicationInfo(java.lang.String p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return withFakeUid(GmsResolver.getApplicationInfo(base, state, p0, p1));
    }'''
assert old2 in s, 'getApplicationInfo 未找到'
s = s.replace(old2, new2, 1)

# ---------- 3) getPackageInfo（String 版）改写 uid ----------
old3 = '''    public android.content.pm.PackageInfo getPackageInfo(java.lang.String p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {'''
idx = s.index(old3)
end_brace = s.index('    }', idx)
body = s[idx:end_brace]
if 'withFakeUid' not in body:
    new_body = body.replace('return GmsResolver.getPackageInfo(base, state, p0, p1);',
                            'return withFakeUid(GmsResolver.getPackageInfo(base, state, p0, p1));')
    if new_body == body:
        # 形式不同，退化为"整段包一层"：return ... → return withFakeUid(...)
        new_body = body.replace('return ', 'return withFakeUid(', 1)
        # 末尾补右括号
        new_body = new_body.rstrip()
        assert new_body.endswith(';')
        new_body = new_body[:-1] + ');'
    s = s[:idx] + new_body + s[end_brace:]

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestPackageManager: fakeUid 数据面已加入')
