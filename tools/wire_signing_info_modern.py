import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\gms\spoof\SigningInfoSpoof.kt'
s = io.open(P, encoding='utf-8').read()

# 1) create() 顺序：modern → legacy → unsafe
old = '''        val notes = ArrayList<String>(2)
        constructByReflection(certs)?.let {
            lastNote = "reflection"
            return it
        }
        notes += "reflection: $lastNote"'''
new = '''        val notes = ArrayList<String>(3)
        // API 34+ 的新构造（实测 Android 15）：
        //   SigningInfo(int schemeVersion, Collection<Signature>, Collection<PublicKey>, Collection<Signature>)
        constructModern(certs)?.let {
            lastNote = "modern"
            return it
        }
        notes += "modern: $lastNote"

        constructByReflection(certs)?.let {
            lastNote = "reflection"
            return it
        }
        notes += "reflection: $lastNote"'''
assert old in s
s = s.replace(old, new, 1)

# 2) 加 constructModern
anchor = '''    // ---------------------------------------------------------------- 反射'''
add = '''    /**
     * Android 14/15 的新路径。
     *
     * 这些版本里 `SigningInfo` 多了一个包级构造：
     * `SigningInfo(int signatureSchemeVersion, Collection<Signature> signatures,
     *  Collection<PublicKey> publicKeys, Collection<Signature> pastSigningCertificates)`，
     * 而 `SigningDetails` 已经拿不到字段和构造（实测 `declaredFields` 为空），
     * 老路径在这些版本上必然失败。
     */
    private fun constructModern(certs: Array<Signature>): Any? {
        val infoClass = runCatching { Class.forName("android.content.pm.SigningInfo") }
            .getOrNull() ?: return null
        val ctor = infoClass.declaredConstructors.firstOrNull { c ->
            c.parameterCount == 4 &&
                c.parameterTypes[0] == java.lang.Integer.TYPE &&
                c.parameterTypes.drop(1).all { it == java.util.Collection::class.java }
        } ?: run {
            lastNote = "没有 4 参数 Collection 构造"
            return null
        }

        val publicKeys = certs.mapNotNull { publicKeyOf(it) }
        if (publicKeys.isEmpty()) {
            lastNote = "证书里解析不出公钥"
            return null
        }
        return runCatching {
            ctor.isAccessible = true
            // 参数顺序：schemeVersion, signatures, publicKeys, pastSigningCertificates
            ctor.newInstance(SIGNING_BLOCK_V3, certs.toList(), publicKeys, emptyList<Signature>())
        }.onFailure {
            lastNote = "modern 构造抛 ${it.javaClass.simpleName}: ${it.message}"
        }.getOrNull()
    }

    private fun publicKeyOf(signature: Signature): java.security.PublicKey? = runCatching {
        val factory = java.security.cert.CertificateFactory.getInstance("X.509")
        val cert = factory.generateCertificate(
            java.io.ByteArrayInputStream(signature.toByteArray()),
        ) as java.security.cert.X509Certificate
        cert.publicKey
    }.getOrNull()

''' + anchor
assert anchor in s
s = s.replace(anchor, add, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('SigningInfoSpoof: modern 构造已加入')
