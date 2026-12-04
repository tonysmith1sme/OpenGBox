import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\io_redirect.cpp'
s = io.open(P, encoding='utf-8').read()

# ---------- 1) 补 extern "C"：否则 JNI 符号会被 C++ mangled，JVM 找不到 ----------
old = '''JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeSetFakeUid('''
new = '''extern "C" JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeSetFakeUid('''
assert old in s, 'nativeSetFakeUid 未找到'
s = s.replace(old, new, 1)

old2 = '''JNIEXPORT jint JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeGetUid(JNIEnv *env, jobject thiz) {'''
new2 = '''extern "C" JNIEXPORT jint JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeGetUid(JNIEnv *env, jobject thiz) {'''
assert old2 in s
s = s.replace(old2, new2, 1)

# ---------- 2) hook 是否真的装上 ----------
old3 = '''std::atomic<int> g_fake_uid{-1};'''
new3 = '''std::atomic<int> g_fake_uid{-1};
// getuid 的 inline hook 是否真的挂上了。
// 注意：arm64 库在 x86 模拟器上会通过转译层跑，shadowhook_init 会失败 ——
// 这时候规则表照样能用，但 uid 伪造无效，必须如实上报。
std::atomic<bool> g_uid_hooked{false};'''
assert old3 in s
s = s.replace(old3, new3, 1)

old4 = '''    shadowhook_hook_sym_name("libc.so", "getuid", (void *) proxy_getuid, (void **) &orig_getuid);
    shadowhook_hook_sym_name("libc.so", "geteuid", (void *) proxy_geteuid, (void **) &orig_geteuid);'''
new4 = '''    void *uid_stub = shadowhook_hook_sym_name("libc.so", "getuid", (void *) proxy_getuid,
                                              (void **) &orig_getuid);
    shadowhook_hook_sym_name("libc.so", "geteuid", (void *) proxy_geteuid, (void **) &orig_geteuid);
    g_uid_hooked.store(uid_stub != nullptr);
    LOGI("uid hook: %s", uid_stub != nullptr ? "installed" : "failed");'''
assert old4 in s
s = s.replace(old4, new4, 1)

# setFakeUid 的返回值以 g_uid_hooked 为准
old5 = '''#if OBX_HAS_HOOK
    return JNI_TRUE;
#else
    // 没有 hook 后端时 getuid() 拿到的仍是真实 uid，不能声称成功
    return JNI_FALSE;
#endif'''
new5 = '''    // 只有 getuid 真的被接管时才声称成功；否则 getuid() 仍返回真实 uid
    return g_uid_hooked.load() ? JNI_TRUE : JNI_FALSE;'''
assert old5 in s
s = s.replace(old5, new5, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('extern "C" 与 hook 状态上报已修')
