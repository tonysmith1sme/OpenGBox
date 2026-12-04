import io

# ---------- 1) CMakeLists 加 net_guard.cpp ----------
P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\CMakeLists.txt'
s = io.open(P, encoding='utf-8').read()
s = s.replace('set(OBX_SRC io_redirect.cpp prop_redirect.cpp plt_hook.cpp)',
              'set(OBX_SRC io_redirect.cpp prop_redirect.cpp plt_hook.cpp net_guard.cpp)', 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('CMakeLists: net_guard 已加入')

# ---------- 2) io_redirect：JNI_OnLoad 里初始化 ----------
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\io_redirect.cpp'
s2 = io.open(P2, encoding='utf-8').read()
old = '''    obx_prop_init();'''
new = '''    obx_prop_init();
    obx_net_init();'''
assert old in s2
s2 = s2.replace(old, new, 1)

# 前置声明
anchor = '''#if OBX_HAS_PLT_HOOK
extern "C" int obx_plt_hook(const char *symbol, void *replacement, void **original_out);'''
add = '''extern "C" void obx_net_init(void);

''' + anchor
assert anchor in s2
s2 = s2.replace(anchor, add, 1)
io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('io_redirect: obx_net_init 已接入')

# ---------- 3) NativeIo 门面 ----------
P3 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\jni\NativeIo.kt'
s3 = io.open(P3, encoding='utf-8').read()
anchor3 = '''    private external fun nativeReadProp(key: String): String'''
add3 = '''    private external fun nativeReadProp(key: String): String

    /**
     * 下发一条网络黑名单（CIDR），命中时 `connect` 直接返回 ECONNREFUSED。
     *
     * 对应 GBox 的 `Native.addBlockedInetAddress`。风控常靠"能否连上内网/回环"
     * 判断运行环境，阻断后这些探测会表现为连接失败。
     */
    fun blockCidr(cidr: String): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeBlockCidr(cidr) }.getOrDefault(false)
    }

    fun clearBlockedCidrs() {
        if (ensureLoaded() != Status.LOADED) return
        runCatching { nativeClearBlockedCidrs() }
    }

    fun blockedCidrCount(): Int {
        if (ensureLoaded() != Status.LOADED) return 0
        return runCatching { nativeBlockedCidrCount() }.getOrDefault(0)
    }

    /** 自检：尝试连一个地址，返回 errno（0=成功，111=ECONNREFUSED 表示被拦）。 */
    fun testConnect(host: String, port: Int): Int {
        if (ensureLoaded() != Status.LOADED) return -1
        return runCatching { nativeTestConnect(host, port) }.getOrDefault(-1)
    }

    private external fun nativeBlockCidr(cidr: String): Boolean

    private external fun nativeClearBlockedCidrs()

    private external fun nativeBlockedCidrCount(): Int

    private external fun nativeTestConnect(host: String, port: Int): Int'''
assert anchor3 in s3
s3 = s3.replace(anchor3, add3, 1)
io.open(P3, 'w', encoding='utf-8', newline='\n').write(s3)
print('NativeIo: 网络黑名单门面已加入')
