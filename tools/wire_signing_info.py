import io

# ---------- 1) GuestPackageManager：同时替换 signingInfo ----------
P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\gms\compat\GuestPackageManager.java'
s = io.open(P, encoding='utf-8').read()

old_imp = 'import com.tony.opengbox.core.engine.gms.spoof.SpoofSignatures;'
new_imp = '''import com.tony.opengbox.core.engine.gms.spoof.SigningInfoSpoof;
import com.tony.opengbox.core.engine.gms.spoof.SpoofSignatures;'''
assert old_imp in s
s = s.replace(old_imp, new_imp, 1)

old = '''    private PackageInfo withSpoofedSignatures(PackageInfo info) {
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
new = '''    /** 每包缓存一个伪造的 SigningInfo，避免每次查询都重新反射构造。 */
    private final java.util.Map<String, Object> signingInfoCache = new java.util.HashMap<>();

    private PackageInfo withSpoofedSignatures(PackageInfo info) {
        if (!spoofSignatures || info == null) return info;
        Signature spoofed = SpoofSignatures.INSTANCE.signatureFor(info.packageName);
        if (spoofed == null) return info;

        info.signatures = new Signature[]{spoofed};

        // API 28+ 还有 signingInfo（GET_SIGNING_CERTIFICATES）。只换 signatures 的话，
        // 同一个应用换一种查询方式就能看出签名是假的。
        if (android.os.Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) {
            Object fake = signingInfoCache.get(info.packageName);
            if (fake == null) {
                fake = SigningInfoSpoof.INSTANCE.create(new Signature[]{spoofed});
                if (fake != null) signingInfoCache.put(info.packageName, fake);
            }
            if (fake instanceof android.content.pm.SigningInfo) {
                info.signingInfo = (android.content.pm.SigningInfo) fake;
            }
        }

        if (!spoofLogged) {
            spoofLogged = true;
            android.util.Log.i("OpenGBoxSpoof",
                    "签名伪装生效：" + info.packageName + " → "
                            + SpoofSignatures.INSTANCE.spoofedPackages().size() + " 个包在伪装表内"
                            + (SigningInfoSpoof.INSTANCE.isUsable() ? "（含 signingInfo）" : "（signingInfo 不可用）"));
        }
        return info;
    }'''
assert old in s
s = s.replace(old, new, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestPackageManager: signingInfo 替换已加入')

# ---------- 2) SigningInfoSpoof：补 isUsable ----------
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\gms\spoof\SigningInfoSpoof.kt'
s2 = io.open(P2, encoding='utf-8').read()
old2 = '''    /**
     * @return 伪装的 `SigningInfo`；API < 28 或构造失败时返回 null'''
new2 = '''    /** 当前设备/版本上能否伪造（构造一次空签名试探，结果缓存）。 */
    private val usableProbe: Boolean by lazy {
        Build.VERSION.SDK_INT >= 28 &&
            runCatching {
                Class.forName("android.content.pm.SigningInfo")
                Class.forName("android.content.pm.SigningDetails")
            }.isSuccess
    }

    fun isUsable(): Boolean = usableProbe

    /**
     * @return 伪装的 `SigningInfo`；API < 28 或构造失败时返回 null'''
assert old2 in s2
s2 = s2.replace(old2, new2, 1)
io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('SigningInfoSpoof: isUsable 已加入')

# ---------- 3) GuestActivityHost：打印 signingInfo 的 SHA-1 ----------
P3 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s3 = io.open(P3, encoding='utf-8').read()
anchor = '''            }.onFailure { steps += "uid 数据面：查询失败（${it.javaClass.simpleName}）" }'''
add = anchor + '''

            // 签名伪装诊断：走 GET_SIGNING_CERTIFICATES 这条路，确认 signingInfo 也被换了
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    val pi = activity.packageManager.getPackageInfo(
                        activity.packageName,
                        android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES,
                    )
                    val signers = pi.signingInfo?.apkContentsSigners
                    val sha1 = signers?.firstOrNull()?.let { sig ->
                        java.security.MessageDigest.getInstance("SHA-1")
                            .digest(sig.toByteArray())
                            .joinToString("") { "%02x".format(it) }
                    }
                    steps += "签名伪装：signingInfo=${pi.signingInfo != null} " +
                        "signers=${signers?.size ?: 0} sha1=${sha1 ?: "null"}"
                }
            }.onFailure { steps += "签名伪装：查询失败（${it.javaClass.simpleName}）" }'''
assert anchor in s3
s3 = s3.replace(anchor, add, 1)
io.open(P3, 'w', encoding='utf-8', newline='\n').write(s3)
print('GuestActivityHost: signingInfo 诊断已加入')
