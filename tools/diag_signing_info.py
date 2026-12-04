import io

# 1) GuestPackageManager：构造失败时记日志
P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\gms\compat\GuestPackageManager.java'
s = io.open(P, encoding='utf-8').read()

old = '''            Object fake = signingInfoCache.get(info.packageName);
            if (fake == null) {
                fake = SigningInfoSpoof.INSTANCE.create(new Signature[]{spoofed});
                if (fake != null) signingInfoCache.put(info.packageName, fake);
            }'''
new = '''            Object fake = signingInfoCache.get(info.packageName);
            if (fake == null) {
                fake = SigningInfoSpoof.INSTANCE.create(new Signature[]{spoofed});
                if (fake != null) {
                    signingInfoCache.put(info.packageName, fake);
                } else {
                    android.util.Log.w("OpenGBoxSpoof",
                            "signingInfo 构造失败：" + SigningInfoSpoof.INSTANCE.getLastNote());
                }
            }'''
assert old in s
s = s.replace(old, new, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('PM: 失败原因已记日志')

# 2) GuestActivityHost：诊断里带上 lastNote
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s2 = io.open(P2, encoding='utf-8').read()
old2 = '''                    steps += "签名伪装：signingInfo=${pi.signingInfo != null} " +
                        "signers=${signers?.size ?: 0} sha1=${sha1 ?: "null"}"'''
new2 = '''                    steps += "签名伪装：signingInfo=${pi.signingInfo != null} " +
                        "signers=${signers?.size ?: 0} sha1=${sha1 ?: "null"} " +
                        "note=${com.tony.opengbox.core.engine.gms.spoof.SigningInfoSpoof.lastNote}"'''
assert old2 in s2
s2 = s2.replace(old2, new2, 1)
io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('Host: 诊断带 lastNote')
