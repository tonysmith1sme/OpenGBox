import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\io_redirect.cpp'
PROP = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\prop_redirect.cpp'

OLD = 'Java_com_tony_opengbox_core_runtime_NativeIo_'
NEW = 'Java_com_tony_opengbox_core_engine_jni_NativeIo_'

# ---------- 1) 修正 JNI 符号名（旧包路径，绑定一直失败） ----------
for p in (P, PROP):
    s = io.open(p, encoding='utf-8').read()
    n = s.count(OLD)
    if n:
        s = s.replace(OLD, NEW)
        io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
    print('%s: 修正 %d 处 JNI 名' % (p.rsplit('\\', 1)[-1], n))

# ---------- 2) io_redirect.cpp：加 uid 伪造 + 写路径 hook ----------
s = io.open(P, encoding='utf-8').read()

# 2.1 include atomic
s = s.replace('#include <vector>', '#include <vector>\n#include <atomic>', 1)

# 2.2 在原始函数表后追加新指针 + fake uid
anchor = 'thread_local char tl_path[4096];'
add_decl = '''// ---- uid 伪造（GBox 的 setPidSelfUid 等价物）----
// 只影响**本进程内** getuid()/geteuid() 的返回值：应用靠它判断"是不是独立安装"，
// 而这些调用不会经过 Binder（内核盖章的身份在跨进程时由系统填，改不了也不该改）。
std::atomic<int> g_fake_uid{-1};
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
int (*orig_statfs)(const char *, struct statfs *) = nullptr;
int (*orig___statfs)(const char *, struct statfs *) = nullptr;
char *(*orig_realpath)(const char *, char *) = nullptr;
int (*orig_rmdir)(const char *) = nullptr;

''' + anchor
assert anchor in s
s = s.replace(anchor, add_decl, 1)

# 2.3 在 JNI 区之前插入新的 proxy 函数
jni_marker = '// ---------- JNI ----------'
proxies = '''// ---- uid ----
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

static DIR *proxy_opendir(const char *path) {
    return orig_opendir != nullptr ? orig_opendir(map_path(path)) : nullptr;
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

''' + jni_marker
assert jni_marker in s
s = s.replace(jni_marker, proxies, 1)

# 2.4 JNI_OnLoad 里追加 hook
hook_anchor = '''    obx_prop_init();'''
new_hooks = '''    shadowhook_hook_sym_name("libc.so", "mkdir", (void *) proxy_mkdir, (void **) &orig_mkdir);
    shadowhook_hook_sym_name("libc.so", "mkdirat", (void *) proxy_mkdirat, (void **) &orig_mkdirat);
    shadowhook_hook_sym_name("libc.so", "unlink", (void *) proxy_unlink, (void **) &orig_unlink);
    shadowhook_hook_sym_name("libc.so", "unlinkat", (void *) proxy_unlinkat, (void **) &orig_unlinkat);
    shadowhook_hook_sym_name("libc.so", "rmdir", (void *) proxy_rmdir, (void **) &orig_rmdir);
    shadowhook_hook_sym_name("libc.so", "rename", (void *) proxy_rename, (void **) &orig_rename);
    shadowhook_hook_sym_name("libc.so", "renameat", (void *) proxy_renameat, (void **) &orig_renameat);
    shadowhook_hook_sym_name("libc.so", "truncate", (void *) proxy_truncate, (void **) &orig_truncate);
    shadowhook_hook_sym_name("libc.so", "opendir", (void *) proxy_opendir, (void **) &orig_opendir);
    shadowhook_hook_sym_name("libc.so", "statfs", (void *) proxy_statfs, (void **) &orig_statfs);
    shadowhook_hook_sym_name("libc.so", "__statfs", (void *) proxy___statfs, (void **) &orig___statfs);
    shadowhook_hook_sym_name("libc.so", "realpath", (void *) proxy_realpath, (void **) &orig_realpath);

    // uid 伪造：应用侧 getuid() 拿到的是容器分配的假值，而不是宿主 uid
    shadowhook_hook_sym_name("libc.so", "getuid", (void *) proxy_getuid, (void **) &orig_getuid);
    shadowhook_hook_sym_name("libc.so", "geteuid", (void *) proxy_geteuid, (void **) &orig_geteuid);

    obx_prop_init();'''
assert hook_anchor in s
s = s.replace(hook_anchor, new_hooks, 1)

# 2.5 追加 nativeSetFakeUid
s += '''
/**
 * 设置本进程对外暴露的 uid（-1 表示恢复真实值）。
 *
 * 与 GBox 的 `setPidSelfUid` 同一目的：应用一旦用 `getuid()` 拿到宿主 uid，
 * 多开环境就会被识别成"多个实例跑在同一个 uid 下"。
 */
JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeSetFakeUid(
        JNIEnv *env, jobject thiz, jint uid) {
    (void) env;
    (void) thiz;
    g_fake_uid.store(uid, std::memory_order_relaxed);
    LOGI("fake uid -> %d", uid);
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeGetUid(JNIEnv *env, jobject thiz) {
    (void) env;
    (void) thiz;
    return (jint) (orig_getuid != nullptr ? orig_getuid() : 0);
}
'''

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('io_redirect.cpp: uid 伪造 + 写路径 hook 已加入')
