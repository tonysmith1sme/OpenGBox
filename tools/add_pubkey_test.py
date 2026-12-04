import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\test\java\com\tony\opengbox\core\engine\gms\spoof\SpoofSignaturesTest.kt'
s = io.open(P, encoding='utf-8').read()

old = '''    @Test
    fun `伪装表规模固定`() {'''
new = '''    @Test
    fun `证书能解析出公钥（signingInfo 的 modern 构造依赖它）`() {
        val der = SpoofSignatures.certFor("com.google.android.gms")!!
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
        val key = cert.publicKey
        assertNotNull("证书里应有公钥", key)
        assertTrue("公钥算法应为 RSA（Google 这张是 RSA-2048）", key.algorithm.equals("RSA", true))
        assertEquals(2048, (key as java.security.interfaces.RSAPublicKey).modulus.bitLength())
    }

    @Test
    fun `伪装表规模固定`() {'''
assert old in s
s = s.replace(old, new, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('added public key test')
