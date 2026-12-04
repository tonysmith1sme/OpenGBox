import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\gms\spoof\SigningInfoSpoof.kt'
s = io.open(P, encoding='utf-8').read()

# 1) lastNote 改成累积
s = s.replace('''        constructByReflection(certs)?.let {
            lastNote = "reflection"
            return it
        }
        constructByUnsafe(certs)?.let {
            lastNote = "unsafe"
            return it
        }
        if (lastNote.isEmpty()) lastNote = "构造失败"
        return null''',
              '''        val notes = ArrayList<String>(2)
        constructByReflection(certs)?.let {
            lastNote = "reflection"
            return it
        }
        notes += "reflection: $lastNote"
        constructByUnsafe(certs)?.let {
            lastNote = "unsafe"
            return it
        }
        notes += "unsafe: $lastNote"
        lastNote = notes.joinToString("；") + "｜" + describe()
        return null''')

# 2) 加 describe()
anchor = '''    // ---------------------------------------------------------------- 反射'''
add = '''    /**
     * 打印平台类的真实结构（字段名 / 构造器签名）。
     *
     * 这两个类是 @hide，字段名跨版本可能变；构造失败时把它写进日志，
     * 免得每次都靠猜。
     */
    fun describe(): String = runCatching {
        buildString {
            append("SigningDetails{")
            runCatching {
                val c = Class.forName("android.content.pm.SigningDetails")
                c.declaredConstructors.forEach { ctor ->
                    append(ctor.parameterTypes.joinToString(",", "(", ")") { it.simpleName })
                    append(' ')
                }
                append("fields=")
                append(c.declaredFields.joinToString(",") { it.name })
            }.onFailure { append("ERR ").append(it.javaClass.simpleName) }
            append("} SigningInfo{")
            runCatching {
                val c = Class.forName("android.content.pm.SigningInfo")
                c.declaredConstructors.forEach { ctor ->
                    append(ctor.parameterTypes.joinToString(",", "(", ")") { it.simpleName })
                    append(' ')
                }
                append("fields=")
                append(c.declaredFields.joinToString(",") { it.name })
            }.onFailure { append("ERR ").append(it.javaClass.simpleName) }
            append('}')
        }
    }.getOrElse { "describe-failed" }

''' + anchor
assert anchor in s
s = s.replace(anchor, add, 1)

# 3) Unsafe 回填：逐字段记录失败名
s = s.replace('''            val detailsClass = Class.forName("android.content.pm.SigningDetails")
            val details = unsafe.allocateInstance(detailsClass)
            setField(unsafe, detailsClass, details, "mSignatures", certs)
            setField(unsafe, detailsClass, details, "mSignatureSchemeVersion", SIGNING_BLOCK_V3)
            setField(unsafe, detailsClass, details, "mPastSigningCertificates", null)

            val infoClass = Class.forName("android.content.pm.SigningInfo")
            val info = unsafe.allocateInstance(infoClass)
            setField(unsafe, infoClass, info, "mSigningDetails", details)
            info as Any''',
              '''            val detailsClass = Class.forName("android.content.pm.SigningDetails")
            val details = unsafe.allocateInstance(detailsClass)
            var detailErr = ""
            runCatching { setField(unsafe, detailsClass, details, "mSignatures", certs) }
                .onFailure { detailErr = "mSignatures?${it.javaClass.simpleName} " }
            runCatching {
                setField(unsafe, detailsClass, details, "mSignatureSchemeVersion", SIGNING_BLOCK_V3)
            }.onFailure { detailErr += "mSignatureSchemeVersion?${it.javaClass.simpleName} " }
            runCatching { setField(unsafe, detailsClass, details, "mPastSigningCertificates", null) }
            if (detailErr.isNotEmpty()) lastNote = detailErr.trim()

            val infoClass = Class.forName("android.content.pm.SigningInfo")
            val info = unsafe.allocateInstance(infoClass)
            setField(unsafe, infoClass, info, "mSigningDetails", details)
            info as Any''')

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('SigningInfoSpoof: describe/累积日志 已加入')
