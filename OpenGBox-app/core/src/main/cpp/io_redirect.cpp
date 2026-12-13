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
#include <thread>

extern "C" JNIEXPORT jobject JNICALL
Java_com_tony_opengbox_core_engine_reflect_NativeMethods_resolve(
        JNIEnv* env, jobject, jclass owner, jstring name, jstring signature) {
    JavaVM* vm = nullptr;
    env->GetJavaVM(&vm);
    jclass target = static_cast<jclass>(env->NewGlobalRef(owner));
    const char* nameChars = env->GetStringUTFChars(name, nullptr);
    const char* sigChars = env->GetStringUTFChars(signature, nullptr);
    jobject result = nullptr;
    std::thread worker([&] {
        JNIEnv* e = nullptr;
        if (vm->AttachCurrentThread(&e, nullptr) != JNI_OK) return;
        jmethodID method = e->GetStaticMethodID(target, nameChars, sigChars);
        if (method) {
            jobject reflected = e->ToReflectedMethod(target, method, JNI_TRUE);
            if (reflected) result = e->NewGlobalRef(reflected);
        }
        if (e->ExceptionCheck()) e->ExceptionClear();
        vm->DetachCurrentThread();
    });
    worker.join();
    env->ReleaseStringUTFChars(name, nameChars);
    env->ReleaseStringUTFChars(signature, sigChars);
    env->DeleteGlobalRef(target);
    jobject local = result ? env->NewLocalRef(result) : nullptr;
    if (result) env->DeleteGlobalRef(result);
    return local;
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_tony_opengbox_core_engine_reflect_NativeFields_resolve(
        JNIEnv* env, jobject, jclass owner, jstring name, jstring signature, jboolean isStatic) {
    JavaVM* vm = nullptr;
    env->GetJavaVM(&vm);
    jclass target = static_cast<jclass>(env->NewGlobalRef(owner));
    const char* nameChars = env->GetStringUTFChars(name, nullptr);
    const char* sigChars = env->GetStringUTFChars(signature, nullptr);
    jobject result = nullptr;
    std::thread worker([&] {
        JNIEnv* e = nullptr;
        if (vm->AttachCurrentThread(&e, nullptr) != JNI_OK) return;
        jfieldID field = isStatic ? e->GetStaticFieldID(target, nameChars, sigChars)
                                 : e->GetFieldID(target, nameChars, sigChars);
        if (field) {
            jobject reflected = e->ToReflectedField(target, field, isStatic);
            if (reflected) result = e->NewGlobalRef(reflected);
        }
        if (e->ExceptionCheck()) e->ExceptionClear();
        vm->DetachCurrentThread();
    });
    worker.join();
    env->ReleaseStringUTFChars(name, nameChars);
    env->ReleaseStringUTFChars(signature, sigChars);
    env->DeleteGlobalRef(target);
    jobject local = result ? env->NewLocalRef(result) : nullptr;
    if (result) env->DeleteGlobalRef(result);
    return local;
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_tony_opengbox_core_installer_InstallerTransport_settingsTransport(
        JNIEnv* env, jobject, jobject provider) {
    JavaVM* vm = nullptr;
    env->GetJavaVM(&vm);
    jobject target = env->NewGlobalRef(provider);
    jobject result = nullptr;
    std::thread worker([&] {
        JNIEnv* e = nullptr;
        if (vm->AttachCurrentThread(&e, nullptr) != JNI_OK) return;
        jclass type = e->FindClass("android/content/ContentProvider");
        jmethodID method = e->GetMethodID(type, "getIContentProvider", "()Landroid/content/IContentProvider;");
        if (method) {
            jobject value = e->CallObjectMethod(target, method);
            if (value) result = e->NewGlobalRef(value);
        }
        if (e->ExceptionCheck()) e->ExceptionClear();
        vm->DetachCurrentThread();
    });
    worker.join();
    env->DeleteGlobalRef(target);
    jobject local = result ? env->NewLocalRef(result) : nullptr;
    if (result) env->DeleteGlobalRef(result);
    return local;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_installer_InstallerTransport_replace(
        JNIEnv* env, jobject, jobject installer, jobject transport) {
    JavaVM* vm = nullptr;
    env->GetJavaVM(&vm);
    jobject target = env->NewGlobalRef(installer);
    jobject replacement = env->NewGlobalRef(transport);
    bool success = false;
    std::thread worker([&] {
        JNIEnv* nativeEnv = nullptr;
        if (vm->AttachCurrentThread(&nativeEnv, nullptr) != JNI_OK) return;
        jclass type = nativeEnv->GetObjectClass(target);
        jfieldID field = nativeEnv->GetFieldID(type, "mInstaller", "Landroid/content/pm/IPackageInstaller;");
        if (field) {
            nativeEnv->SetObjectField(target, field, replacement);
            success = !nativeEnv->ExceptionCheck();
        }
        if (nativeEnv->ExceptionCheck()) nativeEnv->ExceptionClear();
        vm->DetachCurrentThread();
    });
    worker.join();
    env->DeleteGlobalRef(target);
    env->DeleteGlobalRef(replacement);
    return success ? JNI_TRUE : JNI_FALSE;
}

#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <dirent.h>
#include <sys/statfs.h>
#include <algorithm>
#include <map>
#include <mutex>
#include <set>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>
#include <atomic>

// 两个后端共用一套调用点：arm 走 inline hook，非 arm 走 PLT/GOT 重定位
// 用法：OBX_HOOK_SYM("open", open) —— 第二个参数是**函数短名**，
// 宏自己拼出去 proxy_<name> 与 orig_<name>
#if OBX_HAS_HOOK
#define OBX_HOOK_SYM(sym, name) \
    (shadowhook_hook_sym_name("libc.so", sym, (void *) proxy_##name, (void **) &orig_##name) != nullptr ? 1 : 0)
#define OBX_HOOK_INSTALLED 1
#elif OBX_HAS_PLT_HOOK
#define OBX_HOOK_SYM(sym, name) \
    obx_plt_hook(sym, (void *) proxy_##name, (void **) &orig_##name)
#define OBX_HOOK_INSTALLED 1
#else
#define OBX_HOOK_SYM(sym, name) 0
#define OBX_HOOK_INSTALLED 0
#endif

extern "C" void obx_net_init(void);

#if OBX_HAS_PLT_HOOK
extern "C" int obx_plt_hook(const char *symbol, void *replacement, void **original_out);
extern "C" int obx_plt_rescan(const char *symbol, void *replacement, void **original_out);
#endif

#if OBX_HAS_HOOK
#include "shadowhook.h"
#endif

#define LOG_TAG "OpenGBoxIO"
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {

struct Rule {
    std::string guest;
    std::string host;
};

std::mutex g_mutex;
// 按包名分组：同一进程里跑多个应用时，后设置某个包的规则**不会**清掉其它包的规则。
// 多开实例靠"同包名的不同实例落不同进程"来区分（见 SlotProcesses.indexForInstance）。
std::map<std::string, std::vector<Rule>> g_rules_by_pkg;
// 扁平化后的查找表：按 guest 前缀长度降序，保证最长前缀优先命中。
std::vector<Rule> g_rules;
bool g_enabled = false;

void rebuild_locked() {
    g_rules.clear();
    for (const auto &entry : g_rules_by_pkg) {
        for (const auto &r : entry.second) g_rules.push_back(r);
    }
    std::sort(g_rules.begin(), g_rules.end(), [](const Rule &a, const Rule &b) {
        return a.guest.size() > b.guest.size();
    });
}
bool g_hook_proc_maps = false;
std::set<std::string> g_pid_files;
std::string g_pkg;
std::string g_tmp_dir;
// 该进程"属于"哪个 guest：进程独占时 hook 集合只服务于它（GBox 的一 App 一进程语义）
std::string g_process_owner;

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

// ---- uid 伪造（GBox 的 setPidSelfUid 等价物）----
// 只影响**本进程内** getuid()/geteuid() 的返回值：应用靠它判断"是不是独立安装"，
// 而这些调用不会经过 Binder（内核盖章的身份在跨进程时由系统填，改不了也不该改）。
std::atomic<int> g_fake_uid{-1};
// getuid 的 inline hook 是否真的挂上了。
// 注意：arm64 库在 x86 模拟器上会通过转译层跑，shadowhook_init 会失败 ——
// 这时候规则表照样能用，但 uid 伪造无效，必须如实上报。
std::atomic<bool> g_uid_hooked{false};
uid_t (*orig_getuid)() = nullptr;
uid_t (*orig_geteuid)() = nullptr;

// ---- 写路径 hook ----
int (*orig_mkdir)(const char *, mode_t) = nullptr;
int (*orig_mkdirat)(int, const char *, mode_t) = nullptr;
int (*orig_unlink)(const char *) = nullptr;
int (*orig_unlinkat)(int, const char *, int) = nullptr;
int (*orig_rename)(const char *, const char *) = nullptr;
int (*orig_renameat)(int, const char *, int, const char *) = nullptr;
int (*orig_truncate)(const char *, off_t) = nullptr;
DIR *(*orig_opendir)(const char *) = nullptr;
struct dirent *(*orig_readdir)(DIR *) = nullptr;
struct dirent *(*orig_readdir64)(DIR *) = nullptr;
int (*orig_statfs)(const char *, struct statfs *) = nullptr;
int (*orig___statfs)(const char *, struct statfs *) = nullptr;
char *(*orig_realpath)(const char *, char *) = nullptr;
int (*orig_rmdir)(const char *) = nullptr;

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

// ---- /proc 伪造 ----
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
}

// 递归保护。
//
// 必须要有：`orig_fopen` 虽然是 libc 的真函数，但它**内部调用 open**，
// 而 libc 自己的 GOT 也在我们的改写范围里 —— 于是又回到 proxy_open，
// 再次进到这里，无限递归直到栈溢出（实测 500+ 帧后 SIGSEGV）。
// 目前只做 maps/smaps/cmdline 三类过滤，重入时直接放行原始路径即可。
thread_local bool g_in_proc_filter = false;

struct ProcFilterGuard {
    ProcFilterGuard() { g_in_proc_filter = true; }
    ~ProcFilterGuard() { g_in_proc_filter = false; }
};

// 把 /proc 文件过滤后写入临时文件，返回其 fd。
int open_filtered_proc(const char *path, int flags) {
    if (g_in_proc_filter) {
        // 重入：跳过过滤，直接读真实内容（否则栈溢出）
        return orig_open != nullptr ? orig_open(path, flags, 0600) : -1;
    }
    ProcFilterGuard guard;
    std::string tmp = g_tmp_dir + "/.obx_proc";
    FILE *src = orig_fopen == nullptr ? nullptr : orig_fopen(path, "re");
    if (src == nullptr) return -1;

    FILE *dst = fopen(tmp.c_str(), "we");
    if (dst == nullptr) {
        fclose(src);
        return -1;
    }

    if (is_proc_cmdline(path)) {
        // cmdline 是 \0 分隔的参数串，读它的代码通常整块 read()
        std::string payload;
        {
            std::lock_guard<std::mutex> lock(g_proc_mutex);
            payload = g_fake_cmdline;
        }
        payload.push_back('\0');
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

    if (g_hook_proc_maps && is_proc_filtered(path)) {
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
    if (g_hook_proc_maps && is_proc_filtered(path)) {
        int fd = open_filtered_proc(path, flags);
        if (fd >= 0) return fd;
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
    if (g_hook_proc_maps && dirfd == AT_FDCWD && is_proc_filtered(path)) {
        int fd = open_filtered_proc(path, flags);
        if (fd >= 0) return fd;
    }
    if (dirfd == AT_FDCWD && path != nullptr && path[0] == '/') {
        return orig_openat != nullptr ? orig_openat(dirfd, map_path(path), flags, mode) : -1;
    }
    return orig_openat != nullptr ? orig_openat(dirfd, path, flags, mode) : -1;
}

static FILE *proxy_fopen(const char *path, const char *mode) {
    if (g_hook_proc_maps && is_proc_filtered(path)) {
        int fd = open_filtered_proc(path, O_RDONLY);
        if (fd >= 0) {
            FILE *f = fdopen(fd, mode != nullptr ? mode : "re");
            if (f != nullptr) return f;
            close(fd);
        }
    }
    return orig_fopen != nullptr ? orig_fopen(map_path(path), mode) : nullptr;
}

static FILE *proxy_fopen64(const char *path, const char *mode) {
    if (g_hook_proc_maps && is_proc_filtered(path)) {
        int fd = open_filtered_proc(path, O_RDONLY);
        if (fd >= 0) {
            FILE *f = fdopen(fd, mode != nullptr ? mode : "re");
            if (f != nullptr) return f;
            close(fd);
        }
    }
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

// ---- uid ----
static uid_t proxy_getuid() {
    int fake = g_fake_uid.load(std::memory_order_relaxed);
    if (fake >= 0) return (uid_t) fake;
    return orig_getuid != nullptr ? orig_getuid() : (uid_t) 0;
}

static uid_t proxy_geteuid() {
    int fake = g_fake_uid.load(std::memory_order_relaxed);
    if (fake >= 0) return (uid_t) fake;
    return orig_geteuid != nullptr ? orig_geteuid() : (uid_t) 0;
}

/**
 * 逐级创建父目录。
 *
 * 重定向目标可能落在 `…/external/obb`、`…/external/media` 这类还没建过的位置；
 * 直接 mkdir 会因为父目录不存在而失败，所以先把 host 侧的祖先目录补齐。
 * 只对 host 路径做（map_path 的结果），不动 guest 原来的路径语义。
 */
static void ensure_parent_dirs(const std::string &file) {
    if (orig_mkdir == nullptr) return;
    size_t pos = file.find('/', 1);
    while (pos != std::string::npos) {
        std::string dir = file.substr(0, pos);
        orig_mkdir(dir.c_str(), 0700);
        pos = file.find('/', pos + 1);
    }
}

// ---- 写路径 ----
static int proxy_mkdir(const char *path, mode_t mode) {
    const char *mapped = map_path(path);
    if (mapped != path) ensure_parent_dirs(mapped);
    return orig_mkdir != nullptr ? orig_mkdir(mapped, mode) : -1;
}

static int proxy_mkdirat(int dirfd, const char *path, mode_t mode) {
    const char *mapped = map_path(path);
    if (mapped != path) ensure_parent_dirs(mapped);
    return orig_mkdirat != nullptr ? orig_mkdirat(dirfd, mapped, mode) : -1;
}

static int proxy_unlink(const char *path) {
    return orig_unlink != nullptr ? orig_unlink(map_path(path)) : -1;
}

static int proxy_unlinkat(int dirfd, const char *path, int flags) {
    return orig_unlinkat != nullptr ? orig_unlinkat(dirfd, map_path(path), flags) : -1;
}

static int proxy_rmdir(const char *path) {
    return orig_rmdir != nullptr ? orig_rmdir(map_path(path)) : -1;
}

static int proxy_rename(const char *old_path, const char *new_path) {
    // 两次 map_path 会共用同一个 thread_local 缓冲，必须先拷出来
    std::string from(map_path(old_path));
    std::string to(map_path(new_path));
    if (from != to) {
        const char *mapped_to = map_path(new_path);
        if (mapped_to != new_path) ensure_parent_dirs(mapped_to);
    }
    return orig_rename != nullptr ? orig_rename(from.c_str(), to.c_str()) : -1;
}

static int proxy_renameat(int old_dirfd, const char *old_path, int new_dirfd, const char *new_path) {
    std::string from(map_path(old_path));
    std::string to(map_path(new_path));
    if (from != to) {
        const char *mapped_to = map_path(new_path);
        if (mapped_to != new_path) ensure_parent_dirs(mapped_to);
    }
    return orig_renameat != nullptr ? orig_renameat(old_dirfd, from.c_str(), new_dirfd, to.c_str()) : -1;
}

static int proxy_truncate(const char *path, off_t length) {
    return orig_truncate != nullptr ? orig_truncate(map_path(path), length) : -1;
}

// ---- 路径 hide（对应 GBox 的 Native.addFilterPath）----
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

/** 过滤逻辑（readdir / readdir64 共用）。 */
static struct dirent *filter_readdir(DIR *dir, struct dirent *(*original)(DIR *)) {
    if (original == nullptr) return nullptr;
    // 命中隐藏名的条目直接跳过，返回下一个
    while (true) {
        struct dirent *entry = original(dir);
        if (entry == nullptr) return nullptr;
        if (!is_hidden_name(entry->d_name)) return entry;
    }
}

static struct dirent *proxy_readdir(DIR *dir) {
    return filter_readdir(dir, orig_readdir);
}

// Android 的 libart/libjavacore 用 64 位 off_t 编译，`readdir` 宏会映射到
// `readdir64` —— 只 hook readdir 的话，Java 的 File.list() 完全绕过（实测如此）。
static struct dirent *proxy_readdir64(DIR *dir) {
    return filter_readdir(dir, orig_readdir64);
}

static int proxy_statfs(const char *path, struct statfs *buf) {
    return orig_statfs != nullptr ? orig_statfs(map_path(path), buf) : -1;
}

static int proxy___statfs(const char *path, struct statfs *buf) {
    return orig___statfs != nullptr ? orig___statfs(map_path(path), buf) : -1;
}

static char *proxy_realpath(const char *path, char *resolved) {
    return orig_realpath != nullptr ? orig_realpath(map_path(path), resolved) : nullptr;
}

// ---------- JNI ----------

extern "C" {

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

extern "C" {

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

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void) vm;
    (void) reserved;

#if OBX_HAS_HOOK
    int rc = shadowhook_init(SHADOWHOOK_MODE_UNIQUE, false);
    if (rc != 0) {
        LOGI("shadowhook_init failed: %d", rc);
        return JNI_VERSION_1_6;
    }
#elif OBX_HAS_PLT_HOOK
    LOGI("opengbox-io: 使用 PLT/GOT 重定位后端（本 ABI 无 inline hook）");
#endif

#if OBX_HAS_HOOK || OBX_HAS_PLT_HOOK
    OBX_HOOK_SYM("open", open);
    OBX_HOOK_SYM("open64", open64);
    OBX_HOOK_SYM("__open_2", __open_2);
    OBX_HOOK_SYM("openat", openat);
    OBX_HOOK_SYM("fopen", fopen);
    OBX_HOOK_SYM("fopen64", fopen64);
    OBX_HOOK_SYM("stat", stat);
    OBX_HOOK_SYM("lstat", lstat);
    OBX_HOOK_SYM("access", access);
    OBX_HOOK_SYM("readlink", readlink);

    OBX_HOOK_SYM("mkdir", mkdir);
    OBX_HOOK_SYM("mkdirat", mkdirat);
    OBX_HOOK_SYM("unlink", unlink);
    OBX_HOOK_SYM("unlinkat", unlinkat);
    OBX_HOOK_SYM("rmdir", rmdir);
    OBX_HOOK_SYM("rename", rename);
    OBX_HOOK_SYM("renameat", renameat);
    OBX_HOOK_SYM("truncate", truncate);
    OBX_HOOK_SYM("opendir", opendir);
    // readdir 才能过滤条目；opendir 只负责打开。
    // 两个都要：Java/新代码走 readdir64，C 老代码走 readdir
    OBX_HOOK_SYM("readdir", readdir);
    OBX_HOOK_SYM("readdir64", readdir64);
    OBX_HOOK_SYM("statfs", statfs);
    OBX_HOOK_SYM("__statfs", __statfs);
    OBX_HOOK_SYM("realpath", realpath);

    // uid 伪造：应用侧 getuid() 拿到的是容器分配的假值，而不是宿主 uid
    int uid_ok = OBX_HOOK_SYM("getuid", getuid);
    OBX_HOOK_SYM("geteuid", geteuid);
    g_uid_hooked.store(uid_ok > 0);
    LOGI("uid hook: %s", uid_ok > 0 ? "installed" : "failed");

#endif

    obx_prop_init();
    obx_net_init();

#if OBX_HAS_HOOK
    LOGI("opengbox-io loaded（inline hook 后端：open/stat/写路径 + getuid）");
#elif OBX_HAS_PLT_HOOK
    LOGI("opengbox-io loaded（PLT/GOT hook 后端：open/stat/写路径 + getuid）");
#else
    LOGI("opengbox-io loaded（无 hook 后端）");
#endif
    return JNI_VERSION_1_6;
}

static std::string to_std_string(JNIEnv *env, jstring s) {
    if (s == nullptr) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out = c == nullptr ? "" : c;
    if (c != nullptr) env->ReleaseStringUTFChars(s, c);
    return out;
}

/**
 * 追加一条重定向规则（按包名分组）。
 *
 * 与服务端旧的 nativeSetRules 不同：**不再清空全局表**，所以同一进程里的多个应用
 * 可以各自拥有自己的规则；重复添加同一包的同一前缀会覆盖旧值（幂等）。
 */
JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeAddRule(
        JNIEnv *env, jobject thiz, jstring pkg, jstring guestPath, jstring hostPath) {
    (void) thiz;
    if (pkg == nullptr || guestPath == nullptr || hostPath == nullptr) return JNI_FALSE;

    std::string p = to_std_string(env, pkg);
    std::string g = to_std_string(env, guestPath);
    std::string h = to_std_string(env, hostPath);
    if (p.empty() || g.empty() || h.empty()) return JNI_FALSE;

    std::lock_guard<std::mutex> lock(g_mutex);
    auto &group = g_rules_by_pkg[p];
    for (auto &r : group) {
        if (r.guest == g) {
            r.host = h;
            rebuild_locked();
            g_enabled = true;
            return JNI_TRUE;
        }
    }
    group.push_back({g, h});
    rebuild_locked();
    g_enabled = true;
    g_pkg = p;
    if (!h.empty()) {
        size_t slash = h.find_last_of('/');
        if (slash != std::string::npos) g_tmp_dir = h.substr(0, slash);
    }
    return JNI_TRUE;
}

/**
 * 声明"本进程属于哪个应用"。
 * @return true 表示本进程独占（之前为空或就是它）；false 表示已被别的应用占用。
 */
JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeSetProcessOwner(
        JNIEnv *env, jobject thiz, jstring pkg) {
    (void) thiz;
    if (pkg == nullptr) return JNI_FALSE;
    std::string p = to_std_string(env, pkg);
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_process_owner.empty()) {
        g_process_owner = p;
        return JNI_TRUE;
    }
    return g_process_owner == p ? JNI_TRUE : JNI_FALSE;
}

/** 当前进程的 owner（空串表示未声明）。 */
JNIEXPORT jstring JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeProcessOwner(JNIEnv *env, jobject thiz) {
    (void) thiz;
    std::lock_guard<std::mutex> lock(g_mutex);
    return env->NewStringUTF(g_process_owner.c_str());
}

/** 清掉某个包的全部规则（重装/重开该实例前调用）。 */
JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeClearRules(
        JNIEnv *env, jobject thiz, jstring pkg) {
    (void) thiz;
    if (pkg == nullptr) return JNI_FALSE;
    std::string p = to_std_string(env, pkg);
    std::lock_guard<std::mutex> lock(g_mutex);
    g_rules_by_pkg.erase(p);
    rebuild_locked();
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeSetEnabled(JNIEnv *env, jobject thiz, jboolean enabled) {
    (void) env;
    (void) thiz;
    std::lock_guard<std::mutex> lock(g_mutex);
    g_enabled = enabled == JNI_TRUE;
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeSetHookProcMaps(
        JNIEnv *env, jobject thiz, jboolean enabled) {
    (void) env;
    (void) thiz;
    std::lock_guard<std::mutex> lock(g_mutex);
    g_hook_proc_maps = enabled == JNI_TRUE;
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeMapPidSelfFile(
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

/**
 * 设置本进程对外暴露的 uid（-1 表示恢复真实值）。
 *
 * 与 GBox 的 `setPidSelfUid` 同一目的：应用一旦用 `getuid()` 拿到宿主 uid，
 * 多开环境就会被识别成"多个实例跑在同一个 uid 下"。
 */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeSetFakeUid(
        JNIEnv *env, jobject thiz, jint uid) {
    (void) env;
    (void) thiz;
    g_fake_uid.store(uid, std::memory_order_relaxed);
    LOGI("fake uid -> %d", uid);
    // 只有 getuid 真的被接管时才声称成功；否则 getuid() 仍返回真实 uid
    return g_uid_hooked.load() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeGetUid(JNIEnv *env, jobject thiz) {
    (void) env;
    (void) thiz;
    return (jint) (orig_getuid != nullptr ? orig_getuid() : 0);
}

// Construct a separate framework facade: never mutate the host PM cached installer.
extern "C" JNIEXPORT jobject JNICALL
Java_com_tony_opengbox_core_installer_InstallerTransport_create(
        JNIEnv* env, jobject, jobject transport, jstring installerPackage, jint userId) {
    JavaVM* vm = nullptr;
    env->GetJavaVM(&vm);
    jobject replacement = env->NewGlobalRef(transport);
    jobject packageName = env->NewGlobalRef(installerPackage);
    jobject result = nullptr;
    std::thread worker([&] {
        JNIEnv* nativeEnv = nullptr;
        if (vm->AttachCurrentThread(&nativeEnv, nullptr) != JNI_OK) return;
        jclass type = nativeEnv->FindClass("android/content/pm/PackageInstaller");
        if (type) {
            jmethodID constructor = nativeEnv->GetMethodID(type, "<init>",
                "(Landroid/content/pm/IPackageInstaller;Ljava/lang/String;Ljava/lang/String;I)V");
            jobject local = nullptr;
            if (constructor) {
                local = nativeEnv->NewObject(type, constructor, replacement, packageName, nullptr, userId);
            } else {
                nativeEnv->ExceptionClear();
                constructor = nativeEnv->GetMethodID(type, "<init>",
                    "(Landroid/content/pm/IPackageInstaller;Ljava/lang/String;I)V");
                if (constructor) local = nativeEnv->NewObject(type, constructor, replacement, packageName, userId);
            }
            if (local && !nativeEnv->ExceptionCheck()) result = nativeEnv->NewGlobalRef(local);
        }
        if (nativeEnv->ExceptionCheck()) nativeEnv->ExceptionClear();
        vm->DetachCurrentThread();
    });
    worker.join();
    env->DeleteGlobalRef(replacement);
    env->DeleteGlobalRef(packageName);
    if (!result) return nullptr;
    jobject local = env->NewLocalRef(result);
    env->DeleteGlobalRef(result);
    return local;
}
