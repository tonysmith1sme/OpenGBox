import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(P, encoding='utf-8').read()

anchor = '''            }.onFailure { steps += "uid 伪装：读取失败（${it.javaClass.simpleName}）" }'''
add = anchor + '''

            // 网络黑名单自检：起一个本地监听端口，对比"拦截前/拦截后"的 connect 结果。
            // 只看"连不上"是不够的 —— 端口没开本来就连不上，必须有一个能连通的基线。
            runCatching {
                val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
                try {
                    val port = server.localPort
                    val before = com.tony.opengbox.core.engine.jni.NativeIo.testConnect("127.0.0.1", port)
                    val added = com.tony.opengbox.core.engine.jni.NativeIo.blockCidr("127.0.0.0/8")
                    val after = com.tony.opengbox.core.engine.jni.NativeIo.testConnect("127.0.0.1", port)
                    val count = com.tony.opengbox.core.engine.jni.NativeIo.blockedCidrCount()
                    com.tony.opengbox.core.engine.jni.NativeIo.clearBlockedCidrs()
                    steps += "网络黑名单：拦截前 errno=$before（0=连通）→ 下发=$added " +
                        "规则数=$count 拦截后 errno=$after（111=ECONNREFUSED 即已拦）"
                } finally {
                    runCatching { server.close() }
                }
            }.onFailure { steps += "网络黑名单：自检失败（${it.javaClass.simpleName}）" }'''
assert anchor in s
s = s.replace(anchor, add, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestActivityHost: 网络黑名单自检已加入')
