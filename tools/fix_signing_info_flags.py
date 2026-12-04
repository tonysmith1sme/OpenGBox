import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\gms\compat\GuestPackageManager.java'
s = io.open(P, encoding='utf-8').read()

# 1) 方法签名加 flags，并按 flags 决定是否填充
old = '''    private PackageInfo withSpoofedSignatures(PackageInfo info) {
        if (!spoofSignatures || info == null) return info;
        Signature spoofed = SpoofSignatures.INSTANCE.signatureFor(info.packageName);
        if (spoofed == null) return info;

        info.signatures = new Signature[]{spoofed};

        // API 28+ 还有 signingInfo（GET_SIGNING_CERTIFICATES）。只换 signatures 的话，
        // 同一个应用换一种查询方式就能看出签名是假的。
        if (android.os.Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) {'''
new = '''    /** `PackageManager.GET_SIGNING_CERTIFICATES`（API 28+）。用字面值避免低版本找不到字段。 */
    private static final int FLAG_SIGNING_CERTIFICATES = 0x08000000;

    private PackageInfo withSpoofedSignatures(PackageInfo info, int flags) {
        if (!spoofSignatures || info == null) return info;
        Signature spoofed = SpoofSignatures.INSTANCE.signatureFor(info.packageName);
        if (spoofed == null) return info;

        info.signatures = new Signature[]{spoofed};

        // API 28+ 还有 signingInfo（GET_SIGNING_CERTIFICATES）。只换 signatures 的话，
        // 同一个应用换一种查询方式就能看出签名是假的。
        //
        // 注意判断的是 **flags 有没有要 signingInfo**，而不是「原对象里有没有」——
        // GMS 三件套的 PackageInfo 是我们自己合成的，signingInfo 本来就是 null，
        // 按后者判断会永远跳过填充。
        boolean wantsSigningInfo = (flags & FLAG_SIGNING_CERTIFICATES) != 0;
        if (android.os.Build.VERSION.SDK_INT >= 28 && wantsSigningInfo) {'''
assert old in s
s = s.replace(old, new, 1)

# 2) 三处调用点补 flags
s = s.replace(
    'return withSpoofedSignatures(withFakeUid(GmsResolver.getPackageInfo(base, state, p0, p1)));',
    'return withSpoofedSignatures(withFakeUid(GmsResolver.getPackageInfo(base, state, p0, p1)), p1);',
    1,
)
s = s.replace(
    '''    public android.content.pm.PackageInfo getPackageInfo(android.content.pm.VersionedPackage p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return withSpoofedSignatures(GmsResolver.getPackageInfo(base, state, p0, p1));
    }''',
    '''    public android.content.pm.PackageInfo getPackageInfo(android.content.pm.VersionedPackage p0, int p1) throws android.content.pm.PackageManager.NameNotFoundException {
        return withSpoofedSignatures(GmsResolver.getPackageInfo(base, state, p0, p1), p1);
    }''',
    1,
)
s = s.replace(
    '''        PackageInfo info = base.getPackageArchiveInfo(archiveFilePath, flags);
        return withSpoofedSignatures(info);''',
    '''        PackageInfo info = base.getPackageArchiveInfo(archiveFilePath, flags);
        return withSpoofedSignatures(info, flags);''',
    1,
)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestPackageManager: signingInfo 按 flags 填充')
