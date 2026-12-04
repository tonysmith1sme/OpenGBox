import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\io_redirect.cpp'
s = io.open(P, encoding='utf-8').read()

# 1) 声明 orig_readdir（紧跟 orig_opendir）
decl = 'DIR *(*orig_opendir)(const char *) = nullptr;'
assert decl in s
s = s.replace(decl, decl + '\nstruct dirent *(*orig_readdir)(DIR *) = nullptr;', 1)

# 2) 隐藏集合 + readdir 过滤
old_opendir = '''static DIR *proxy_opendir(const char *path) {
    return orig_opendir != nullptr ? orig_opendir(map_path(path)) : nullptr;
}'''
new_opendir = '''// ---- 路径 hide（对应 GBox 的 Native.addFilterPath）----
// 应用扫描目录时看不到被隐藏的条目。与"重定向"不同：文件真实存在，
// 只是遍历结果里被摘掉 —— 用来藏掉容器自身的痕迹目录。
std::mutex g_hide_mutex;
std::set<std::string> g_hide_names;

bool is_hidden_name(const char *name) {
    if (name == nullptr) return false;
    std::lock_guard<std::mutex> lock(g_hide_mutex);
    return g_hide_names.count(name) > 0;
}

static DIR *proxy_opendir(const char *path) {
    return orig_opendir != nullptr ? orig_opendir(map_path(path)) : nullptr;
}

static struct dirent *proxy_readdir(DIR *dir) {
    if (orig_readdir == nullptr) return nullptr;
    // 命中隐藏名的条目直接跳过，返回下一个
    while (true) {
        struct dirent *entry = orig_readdir(dir);
        if (entry == nullptr) return nullptr;
        if (!is_hidden_name(entry->d_name)) return entry;
    }
}'''
assert old_opendir in s
s = s.replace(old_opendir, new_opendir, 1)

# 3) 注册 hook
old_hook = '    OBX_HOOK_SYM("opendir", opendir);'
assert old_hook in s
s = s.replace(old_hook, old_hook + '\n    // readdir 才能过滤条目；opendir 只负责打开\n    OBX_HOOK_SYM("readdir", readdir);', 1)

# 4) JNI
anchor_jni = 'JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {'
jni = '''extern "C" {

/** 隐藏一个目录项名（遍历时跳过）。 */
JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeAddHideName(
        JNIEnv *env, jobject thiz, jstring name) {
    (void) thiz;
    if (name == nullptr) return JNI_FALSE;
    const char *c = env->GetStringUTFChars(name, nullptr);
    std::string text = c == nullptr ? "" : c;
    if (c != nullptr) env->ReleaseStringUTFChars(name, c);
    if (text.empty()) return JNI_FALSE;
    {
        std::lock_guard<std::mutex> lock(g_hide_mutex);
        g_hide_names.insert(text);
    }
    LOGI("hide dir entry: %s", text.c_str());
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeClearHideNames(
        JNIEnv *env, jobject thiz) {
    (void) env;
    (void) thiz;
    std::lock_guard<std::mutex> lock(g_hide_mutex);
    g_hide_names.clear();
}

JNIEXPORT jint JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeHideNameCount(
        JNIEnv *env, jobject thiz) {
    (void) env;
    (void) thiz;
    std::lock_guard<std::mutex> lock(g_hide_mutex);
    return static_cast<jint>(g_hide_names.size());
}

}  // extern "C"

''' + anchor_jni
assert anchor_jni in s
s = s.replace(anchor_jni, jni, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('io_redirect: 路径 hide 已加入（含 readdir hook）')

# 5) NativeIo 门面
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\jni\NativeIo.kt'
s2 = io.open(P2, encoding='utf-8').read()
anchor2 = '    private external fun nativeTestConnect(host: String, port: Int): Int'
add2 = anchor2 + '''

    /**
     * 隐藏一个目录项名：`opendir` + `readdir` 遍历时跳过它。
     *
     * 对应 GBox 的 `Native.addFilterPath`。文件仍然存在（能被 `open` 打开），
     * 只是枚举目录时看不到。
     */
    fun addHideName(name: String): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeAddHideName(name) }.getOrDefault(false)
    }

    fun clearHideNames() {
        if (ensureLoaded() != Status.LOADED) return
        runCatching { nativeClearHideNames() }
    }

    fun hideNameCount(): Int {
        if (ensureLoaded() != Status.LOADED) return 0
        return runCatching { nativeHideNameCount() }.getOrDefault(0)
    }

    private external fun nativeAddHideName(name: String): Boolean

    private external fun nativeClearHideNames()

    private external fun nativeHideNameCount(): Int'''
assert anchor2 in s2
s2 = s2.replace(anchor2, add2, 1)
io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('NativeIo: 路径 hide 门面已加入')
