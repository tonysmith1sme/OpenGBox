import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\gms\compat\GuestPackageManager.java'
s = io.open(P, encoding='utf-8').read()

# ---------- 1) import ----------
old_imp = 'import android.content.pm.VersionedPackage;'
new_imp = '''import android.content.pm.Signature;
import android.content.pm.VersionedPackage;
import com.tony.opengbox.core.engine.gms.spoof.SpoofSignatures;'''
assert old_imp in s
s = s.replace(old_imp, new_imp, 1)

# ---------- 2) 开关字段 + 构造重载 ----------
old_ctor = '''    public GuestPackageManager(PackageManager base, GmsPackageState state, int fakeUid) {
        this.base = base;
        this.state = state;
        this.fakeUid = fakeUid;
    }'''
new_ctor = '''    public GuestPackageManager(PackageManager base, GmsPackageState state, int fakeUid) {
        this(base, state, fakeUid, true);
    }

    /** @param spoofSignatures 是否把伪装表里的包签名换成正版证书（见 SpoofSignatures） */
    public GuestPackageManager(PackageManager base, GmsPackageState state, int fakeUid,
                               boolean spoofSignatures) {
        this.base = base;
        this.state = state;
        this.fakeUid = fakeUid;
        this.spoofSignatures = spoofSignatures;
    }

    private final boolean spoofSignatures;
    private boolean spoofLogged = false;

    /**
     * 把 {@link PackageInfo#signatures} 换成正版证书。
     *
     * 签名校验只比对证书字节，不验证「这个 APK 是否真被该证书签过」，
     * 所以替换 DER 就足以让 `getPackageInfo(GET_SIGNATURES)` 的调用方认为
     * 这是 Google（或 microG）签名的包。
     */
    private PackageInfo withSpoofedSignatures(PackageInfo info) {
        if (!spoofSignatures || info == null) return info;
        Signature spoofed = SpoofSignatures.INSTANCE.signatureFor(info.packageName);
        if (spoofed == null) return info;
        info.signatures = new Signature[]{spoofed};
        if (!spoofLogged) {
            spoofLogged = true;
            android.util.Log.i("OpenGBoxSpoof",
                    "签名伪装生效：" + info.packageName + " → "
                            + SpoofSignatures.INSTANCE.spoofedPackages().size() + " 个包在伪装表内");
        }
        return info;
    }'''
assert old_ctor in s
s = s.replace(old_ctor, new_ctor, 1)

# ---------- 3) getPackageInfo(String,int) 包一层 ----------
old_gpi = '''    public android.content.pm.PackageInfo getPackageInfo(java.lang.String p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return withFakeUid(GmsResolver.getPackageInfo(base, state, p0, p1));
    }'''
new_gpi = '''    public android.content.pm.PackageInfo getPackageInfo(java.lang.String p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return withSpoofedSignatures(withFakeUid(GmsResolver.getPackageInfo(base, state, p0, p1)));
    }'''
assert old_gpi in s
s = s.replace(old_gpi, new_gpi, 1)

# ---------- 4) getPackageInfo(VersionedPackage,int) ----------
old_gpv = '''    public android.content.pm.PackageInfo getPackageInfo(android.content.pm.VersionedPackage p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return GmsResolver.getPackageInfo(base, state, p0, p1);
    }'''
new_gpv = '''    public android.content.pm.PackageInfo getPackageInfo(android.content.pm.VersionedPackage p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return withSpoofedSignatures(GmsResolver.getPackageInfo(base, state, p0, p1));
    }'''
assert old_gpv in s
s = s.replace(old_gpv, new_gpv, 1)

# ---------- 5) checkSignatures 两个重载 ----------
old_cs1 = '''    public int checkSignatures(int p0, int p1) {
        return base.checkSignatures(p0, p1);
    }'''
new_cs1 = '''    public int checkSignatures(int p0, int p1) {
        // 同一个伪 uid 一定「同签名」；否则交给宿主判断
        if (spoofSignatures && p0 == p1) return PackageManager.SIGNATURE_MATCH;
        return runCatchingInt(p0, p1);
    }'''
assert old_cs1 in s
s = s.replace(old_cs1, new_cs1, 1)

old_cs2 = '''    public int checkSignatures(java.lang.String p0, java.lang.String p1) {
        return base.checkSignatures(p0, p1);
    }'''
new_cs2 = '''    public int checkSignatures(java.lang.String p0, java.lang.String p1) {
        // 两个包都伪装成同一张证书（例如 GMS 与 Play Store）→ 视为同签名
        if (spoofSignatures && SpoofSignatures.INSTANCE.sameIdentity(p0, p1)) {
            return PackageManager.SIGNATURE_MATCH;
        }
        try {
            return base.checkSignatures(p0, p1);
        } catch (Throwable t) {
            // guest 包在宿主里并不存在，问宿主要签名只会抛异常
            return PackageManager.SIGNATURE_UNKNOWN_PACKAGE;
        }
    }

    private int runCatchingInt(int p0, int p1) {
        try {
            return base.checkSignatures(p0, p1);
        } catch (Throwable t) {
            return PackageManager.SIGNATURE_UNKNOWN_PACKAGE;
        }
    }'''
assert old_cs2 in s
s = s.replace(old_cs2, new_cs2, 1)

# ---------- 6) 新增 getPackageArchiveInfo（非 abstract，之前没生成） ----------
anchor = '''    @Override
    public android.content.pm.PackageInfo getPackageInfo(java.lang.String p0, int p1)'''
add = '''    /**
     * 从 APK 归档读包信息。
     *
     * 这个方法是 public 非 abstract，原来的委托块里没有它；但 microG 自检的
     * `firstSignatureDigest(context, pkg, archive = true)` 走的正是它 ——
     * 不覆盖的话，从「已安装包」读到的是伪签名、从「APK 文件」读到的是真签名，
     * 两处不一致会直接被判定为篡改。
     */
    @Override
    public PackageInfo getPackageArchiveInfo(String archiveFilePath, int flags) {
        PackageInfo info = base.getPackageArchiveInfo(archiveFilePath, flags);
        return withSpoofedSignatures(info);
    }

''' + anchor
assert anchor in s
s = s.replace(anchor, add, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestPackageManager: 签名伪装已接入')
