// OpenGBox IO 重定向（照搬 GBox libvlitecore 的行为）
//
// 职责：
//   1. 把 /data/data/<pkg>、/data/user/0/<pkg>、外部存储 Android/data|obb|media/<pkg>
//      重定向到容器私有目录（GBox 的 start_iobox / start_fp）；
//   2. 隐藏 Hook 痕迹：/proc/self/maps 过滤掉 libopengbox-io / libshadowhook 的行
//      （GBox 的 Native.setHookProcMaps）；
//   3. 伪造 /proc/self/cmdline（GBox 的 mapPidSelfFile）。
//
// 说明：属性伪装在 prop_redirect.cpp。

#include <jni.h>

#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <map>
#include <mutex>
#include <set>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

#include "shadowhook.h"

#define LOG_TAG "OpenGBoxIO"
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {

struct Rule {
    std::string guest;
    std::string host;
};

std::mutex g_mutex;
std::vector<Rule> g_rules;
bool g_enabled = false;
bool g_hook_proc_maps = false;
std::set<std::string> g_pid_files;
std::string g_pkg;
std::string g_tmp_dir;

// ---- 原始函数 ----
int (*orig_open)(const char *, int, ...) = nullptr;
int (*orig_open64)(const char *, int, ...) = nullptr;
int (*orig___open_2)(const char *, int) = nullptr;
int (*orig_openat)(int, const char *, int, ...) = nullptr;
FILE *(*orig_fopen)(const char *, const char *) = nullptr;
FILE *(*orig_fopen64)(const char *, const char *) = nullptr;
int (*orig_stat)(const char *, struct stat *) = nullptr;
int (*orig_lstat)(const char *, struct stat *) = nullptr;
int (*orig_access)(const char *, int) = nullptr;
ssize_t (*orig_readlink)(const char *, char *, size_t) = nullptr;

thread_local char tl_path[4096];

bool starts_with(const char *s, const std::string &prefix) {
    return prefix.size() <= strlen(s) && strncmp(s, prefix.c_str(), prefix.size()) == 0;
}

// 返回重定向后的路径；不需要重定向时返回原指针。
const char *map_path(const char *path) {
    if (!g_enabled || path == nullptr) return path;

    std::string p(path);
    // 只处理绝对路径
    if (p.empty() || p[0] != '/') return path;

    std::lock_guard<std::mutex> lock(g_mutex);
    for (const auto &rule : g_rules) {
        if (starts_with(path, rule.guest)) {
            std::string mapped = rule.host + p.substr(rule.guest.size());
            if (mapped.size() + 1 >= sizeof(tl_path)) return path;
            memcpy(tl_path, mapped.c_str(), mapped.size() + 1);
            return tl_path;
        }
    }
    return path;
}

bool is_proc_maps(const char *path) {
    if (path == nullptr) return false;
    return strcmp(path, "/proc/self/maps") == 0 || strcmp(path, "/proc/self/smaps") == 0;
}

// 把 /proc/self/maps 过滤后写入临时文件，返回其 fd。
int open_filtered_proc(const char *path, int flags) {
    std::string tmp = g_tmp_dir + "/.obx_proc";
    FILE *src = orig_fopen == nullptr ? nullptr : orig_fopen(path, "re");
    if (src == nullptr) return -1;

    FILE *dst = fopen(tmp.c_str(), "we");
    if (dst == nullptr) {
        fclose(src);
        return -1;
    }

    bool maps = strcmp(path, "/proc/self/maps") == 0;
    char line[4096];
    while (fgets(line, sizeof(line), src) != nullptr) {
        if (maps && (strstr(line, "opengbox-io") != nullptr ||
                     strstr(line, "shadowhook") != nullptr ||
                     strstr(line, "libbhook") != nullptr)) {
            continue;
        }
        fputs(line, dst);
    }
    fclose(src);
    fclose(dst);

    return orig_open(tmp.c_str(), flags, 0600);
}

} // namespace

extern "C" {

/** 属性 Hook 的初始化入口（定义在 prop_redirect.cpp）。 */
extern void obx_prop_init(void);

static int proxy_open(const char *path, int flags, ...) {
    mode_t mode = 0;
    if ((flags & O_CREAT) != 0) {
        va_list ap;
        va_start(ap, flags);
        mode = static_cast<mode_t>(va_arg(ap, int));
        va_end(ap);
    }

    if (g_hook_proc_maps && is_proc_maps(path)) {
        int fd = open_filtered_proc(path, flags);
        if (fd >= 0) return fd;
    }

    return orig_open != nullptr ? orig_open(map_path(path), flags, mode) : -1;
}

static int proxy_open64(const char *path, int flags, ...) {
    mode_t mode = 0;
    if ((flags & O_CREAT) != 0) {
        va_list ap;
        va_start(ap, flags);
        mode = static_cast<mode_t>(va_arg(ap, int));
        va_end(ap);
    }
    return orig_open64 != nullptr ? orig_open64(map_path(path), flags, mode) : -1;
}

static int proxy___open_2(const char *path, int flags) {
    return orig___open_2 != nullptr ? orig___open_2(map_path(path), flags) : -1;
}

static int proxy_openat(int dirfd, const char *path, int flags, ...) {
    mode_t mode = 0;
    if ((flags & O_CREAT) != 0) {
        va_list ap;
        va_start(ap, flags);
        mode = static_cast<mode_t>(va_arg(ap, int));
        va_end(ap);
    }
    if (dirfd == AT_FDCWD && path != nullptr && path[0] == '/') {
        return orig_openat != nullptr ? orig_openat(dirfd, map_path(path), flags, mode) : -1;
    }
    return orig_openat != nullptr ? orig_openat(dirfd, path, flags, mode) : -1;
}

static FILE *proxy_fopen(const char *path, const char *mode) {
    return orig_fopen != nullptr ? orig_fopen(map_path(path), mode) : nullptr;
}

static FILE *proxy_fopen64(const char *path, const char *mode) {
    return orig_fopen64 != nullptr ? orig_fopen64(map_path(path), mode) : nullptr;
}

static int proxy_stat(const char *path, struct stat *buf) {
    return orig_stat != nullptr ? orig_stat(map_path(path), buf) : -1;
}

static int proxy_lstat(const char *path, struct stat *buf) {
    return orig_lstat != nullptr ? orig_lstat(map_path(path), buf) : -1;
}

static int proxy_access(const char *path, int mode) {
    return orig_access != nullptr ? orig_access(map_path(path), mode) : -1;
}

static ssize_t proxy_readlink(const char *path, char *buf, size_t size) {
    return orig_readlink != nullptr ? orig_readlink(map_path(path), buf, size) : -1;
}

// ---------- JNI ----------

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void) vm;
    (void) reserved;

    int rc = shadowhook_init(SHADOWHOOK_MODE_UNIQUE, false);
    if (rc != 0) {
        LOGI("shadowhook_init failed: %d", rc);
        return JNI_VERSION_1_6;
    }

    shadowhook_hook_sym_name("libc.so", "open", (void *) proxy_open, (void **) &orig_open);
    shadowhook_hook_sym_name("libc.so", "open64", (void *) proxy_open64, (void **) &orig_open64);
    shadowhook_hook_sym_name("libc.so", "__open_2", (void *) proxy___open_2, (void **) &orig___open_2);
    shadowhook_hook_sym_name("libc.so", "openat", (void *) proxy_openat, (void **) &orig_openat);
    shadowhook_hook_sym_name("libc.so", "fopen", (void *) proxy_fopen, (void **) &orig_fopen);
    shadowhook_hook_sym_name("libc.so", "fopen64", (void *) proxy_fopen64, (void **) &orig_fopen64);
    shadowhook_hook_sym_name("libc.so", "stat", (void *) proxy_stat, (void **) &orig_stat);
    shadowhook_hook_sym_name("libc.so", "lstat", (void *) proxy_lstat, (void **) &orig_lstat);
    shadowhook_hook_sym_name("libc.so", "access", (void *) proxy_access, (void **) &orig_access);
    shadowhook_hook_sym_name("libc.so", "readlink", (void *) proxy_readlink, (void **) &orig_readlink);

    obx_prop_init();

    LOGI("opengbox-io loaded, hooks installed");
    return JNI_VERSION_1_6;
}

JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_runtime_NativeIo_nativeSetRules(
        JNIEnv *env, jobject thiz, jstring pkg, jstring guestData, jstring guestExt,
        jstring hostData, jstring hostExt) {
    (void) thiz;
    if (pkg == nullptr || guestData == nullptr || hostData == nullptr) return JNI_FALSE;

    auto to_string = [env](jstring s) -> std::string {
        if (s == nullptr) return {};
        const char *c = env->GetStringUTFChars(s, nullptr);
        std::string out = c == nullptr ? "" : c;
        if (c != nullptr) env->ReleaseStringUTFChars(s, c);
        return out;
    };

    std::string p = to_string(pkg);
    std::string gd = to_string(guestData);
    std::string ge = to_string(guestExt);
    std::string hd = to_string(hostData);
    std::string he = to_string(hostExt);

    std::lock_guard<std::mutex> lock(g_mutex);
    g_pkg = p;
    g_rules.clear();
    if (!gd.empty() && !hd.empty()) {
        g_rules.push_back({gd, hd});
        // /data/user/0/<pkg> 与 /data/data/<pkg> 指向同一处
        if (gd.rfind("/data/data/", 0) == 0) {
            g_rules.push_back({"/data/user/0/" + p, hd});
            g_rules.push_back({"/data/user_de/0/" + p, hd});
        }
    }
    if (!ge.empty() && !he.empty()) {
        g_rules.push_back({ge, he});
        size_t pos = ge.find("/Android/data/");
        if (pos != std::string::npos) {
            std::string root = ge.substr(0, pos);
            g_rules.push_back({root + "/Android/obb/" + p, he + "/obb"});
            g_rules.push_back({root + "/Android/media/" + p, he + "/media"});
        }
    }
    g_enabled = true;
    g_tmp_dir = hd.empty() ? hd : hd.substr(0, hd.find_last_of('/'));
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_runtime_NativeIo_nativeSetEnabled(JNIEnv *env, jobject thiz, jboolean enabled) {
    (void) env;
    (void) thiz;
    std::lock_guard<std::mutex> lock(g_mutex);
    g_enabled = enabled == JNI_TRUE;
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_runtime_NativeIo_nativeSetHookProcMaps(
        JNIEnv *env, jobject thiz, jboolean enabled) {
    (void) env;
    (void) thiz;
    std::lock_guard<std::mutex> lock(g_mutex);
    g_hook_proc_maps = enabled == JNI_TRUE;
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_runtime_NativeIo_nativeMapPidSelfFile(
        JNIEnv *env, jobject thiz, jstring name, jboolean enabled) {
    (void) thiz;
    if (name == nullptr) return JNI_FALSE;
    const char *c = env->GetStringUTFChars(name, nullptr);
    std::string n = c == nullptr ? "" : c;
    if (c != nullptr) env->ReleaseStringUTFChars(name, c);

    std::lock_guard<std::mutex> lock(g_mutex);
    if (enabled == JNI_TRUE) {
        g_pid_files.insert(n);
        if (n == "maps" || n == "smaps") g_hook_proc_maps = true;
    } else {
        g_pid_files.erase(n);
    }
    return JNI_TRUE;
}

} // extern "C"
