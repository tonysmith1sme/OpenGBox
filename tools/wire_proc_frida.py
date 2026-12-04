import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\io_redirect.cpp'
s = io.open(P, encoding='utf-8').read()

# 1) 扩展：cmdline 伪造 + frida 关键词过滤
old = '''bool is_proc_maps(const char *path) {
    if (path == nullptr) return false;
    return strcmp(path, "/proc/self/maps") == 0 || strcmp(path, "/proc/self/smaps") == 0;
}'''
new = '''// ---- /proc 伪造 ----
// maps/smaps：过滤掉 hook 库与（可选）frida 痕迹
// cmdline：整个文件换成伪装后的进程名（容器里真实值是宿主包名，直接暴露环境）
std::mutex g_proc_mutex;
std::string g_fake_cmdline;
bool g_hook_proc_cmdline = false;
bool g_frida_hide = false;

bool is_proc_maps(const char *path) {
    if (path == nullptr) return false;
    return strcmp(path, "/proc/self/maps") == 0 || strcmp(path, "/proc/self/smaps") == 0;
}

bool is_proc_cmdline(const char *path) {
    return g_hook_proc_cmdline && path != nullptr && strcmp(path, "/proc/self/cmdline") == 0;
}

bool is_proc_filtered(const char *path) {
    return is_proc_maps(path) || is_proc_cmdline(path);
}

/** 该行是否应当从 maps 里抹掉。 */
bool should_skip_map_line(const char *line, bool fridaHide) {
    if (line == nullptr) return false;
    if (strstr(line, "opengbox-io") != nullptr) return true;
    if (strstr(line, "shadowhook") != nullptr) return true;
    if (strstr(line, "libbhook") != nullptr) return true;
    if (fridaHide) {
        // frida 注入后的典型映射名
        if (strstr(line, "frida") != nullptr) return true;
        if (strstr(line, "gum-js-loop") != nullptr) return true;
        if (strstr(line, "gadget") != nullptr) return true;
        if (strstr(line, "linjector") != nullptr) return true;
    }
    return false;
}'''
assert old in s
s = s.replace(old, new, 1)

# 2) open_filtered_proc：支持 cmdline
old2 = '''    bool maps = strcmp(path, "/proc/self/maps") == 0;
    char line[4096];
    while (fgets(line, sizeof(line), src) != nullptr) {
        if (maps && (strstr(line, "opengbox-io") != nullptr ||
                     strstr(line, "shadowhook") != nullptr ||
                     strstr(line, "libbhook") != nullptr)) {
            continue;
        }
        fputs(line, dst);
    }
    fclose(src);'''
new2 = '''    if (is_proc_cmdline(path)) {
        // cmdline 是 \\0 分隔的参数串，读它的代码通常整块 read()
        std::string payload;
        {
            std::lock_guard<std::mutex> lock(g_proc_mutex);
            payload = g_fake_cmdline;
        }
        payload.push_back('\\0');
        fwrite(payload.data(), 1, payload.size(), dst);
        fclose(src);
        fclose(dst);
        return orig_open(tmp.c_str(), flags, 0600);
    }

    bool fridaHide;
    {
        std::lock_guard<std::mutex> lock(g_proc_mutex);
        fridaHide = g_frida_hide;
    }
    char line[4096];
    while (fgets(line, sizeof(line), src) != nullptr) {
        if (should_skip_map_line(line, fridaHide)) continue;
        fputs(line, dst);
    }
    fclose(src);'''
assert old2 in s
s = s.replace(old2, new2, 1)

# 3) proxy_open：改用 is_proc_filtered
s = s.replace('''    if (g_hook_proc_maps && is_proc_maps(path)) {
        int fd = open_filtered_proc(path, flags);
        if (fd >= 0) return fd;
    }''',
'''    if (g_hook_proc_maps && is_proc_filtered(path)) {
        int fd = open_filtered_proc(path, flags);
        if (fd >= 0) return fd;
    }''', 1)

# 4) open64 / openat / fopen / fopen64 也走过滤（Java 可能用其中任一入口）
s = s.replace('''    return orig_open64 != nullptr ? orig_open64(map_path(path), flags, mode) : -1;
}''',
'''    if (g_hook_proc_maps && is_proc_filtered(path)) {
        int fd = open_filtered_proc(path, flags);
        if (fd >= 0) return fd;
    }
    return orig_open64 != nullptr ? orig_open64(map_path(path), flags, mode) : -1;
}''', 1)

s = s.replace('''    if (dirfd == AT_FDCWD && path != nullptr && path[0] == '/') {
        return orig_openat != nullptr ? orig_openat(dirfd, map_path(path), flags, mode) : -1;
    }''',
'''    if (g_hook_proc_maps && dirfd == AT_FDCWD && is_proc_filtered(path)) {
        int fd = open_filtered_proc(path, flags);
        if (fd >= 0) return fd;
    }
    if (dirfd == AT_FDCWD && path != nullptr && path[0] == '/') {
        return orig_openat != nullptr ? orig_openat(dirfd, map_path(path), flags, mode) : -1;
    }''', 1)

s = s.replace('''static FILE *proxy_fopen(const char *path, const char *mode) {
    return orig_fopen != nullptr ? orig_fopen(map_path(path), mode) : nullptr;
}''',
'''static FILE *proxy_fopen(const char *path, const char *mode) {
    if (g_hook_proc_maps && is_proc_filtered(path)) {
        int fd = open_filtered_proc(path, O_RDONLY);
        if (fd >= 0) {
            FILE *f = fdopen(fd, mode != nullptr ? mode : "re");
            if (f != nullptr) return f;
            close(fd);
        }
    }
    return orig_fopen != nullptr ? orig_fopen(map_path(path), mode) : nullptr;
}''', 1)

s = s.replace('''static FILE *proxy_fopen64(const char *path, const char *mode) {
    return orig_fopen64 != nullptr ? orig_fopen64(map_path(path), mode) : nullptr;
}''',
'''static FILE *proxy_fopen64(const char *path, const char *mode) {
    if (g_hook_proc_maps && is_proc_filtered(path)) {
        int fd = open_filtered_proc(path, O_RDONLY);
        if (fd >= 0) {
            FILE *f = fdopen(fd, mode != nullptr ? mode : "re");
            if (f != nullptr) return f;
            close(fd);
        }
    }
    return orig_fopen64 != nullptr ? orig_fopen64(map_path(path), mode) : nullptr;
}''', 1)

# 5) JNI：伪造 cmdline / frida 开关
anchor_jni = 'JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {'
jni = '''extern "C" {

/** 伪造 /proc/self/cmdline 的内容（通常是 guest 包名）。 */
JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeSetFakeCmdline(
        JNIEnv *env, jobject thiz, jstring value) {
    (void) thiz;
    if (value == nullptr) return JNI_FALSE;
    const char *c = env->GetStringUTFChars(value, nullptr);
    std::string text = c == nullptr ? "" : c;
    if (c != nullptr) env->ReleaseStringUTFChars(value, c);
    if (text.empty()) return JNI_FALSE;
    {
        std::lock_guard<std::mutex> lock(g_proc_mutex);
        g_fake_cmdline = text;
        g_hook_proc_cmdline = true;
    }
    LOGI("fake cmdline: %s", text.c_str());
    return JNI_TRUE;
}

/** 隐藏 frida 注入痕迹（maps 里的 frida/gum/gadget/linjector 行）。 */
JNIEXPORT void JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeSetFridaHide(
        JNIEnv *env, jobject thiz, jboolean enabled) {
    (void) env;
    (void) thiz;
    std::lock_guard<std::mutex> lock(g_proc_mutex);
    g_frida_hide = enabled == JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeIsFridaHide(
        JNIEnv *env, jobject thiz) {
    (void) env;
    (void) thiz;
    std::lock_guard<std::mutex> lock(g_proc_mutex);
    return g_frida_hide ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"

''' + anchor_jni
assert anchor_jni in s
s = s.replace(anchor_jni, jni, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('io_redirect: cmdline 伪造 + frida 过滤 已加入')
