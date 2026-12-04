import io, re

# ---------- 1) CMakeLists：加 plt_hook.cpp 与非 arm 的 PLT 后端 ----------
P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\CMakeLists.txt'
s = io.open(P, encoding='utf-8').read()

old = '''# ---- 架构能力判定 ----
# ShadowHook 2.0.1 的 vendored 版本只带 arm/arm64 后端。
# x86/x86_64 上仍然编译本库，但**不装 hook**：JNI 方法全部可用（规则表、属性表照常维护），
# 只是 map_path 不会接到 libc 上。这样模拟器能验证 JNI 绑定与降级路径不崩，
# 真机（arm）拿到完整能力。
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(SH_ARCH "arm64")
    set(OBX_HAS_HOOK 1)
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(SH_ARCH "arm")
    set(OBX_HAS_HOOK 1)
else()
    set(OBX_HAS_HOOK 0)
endif()

set(OBX_SRC io_redirect.cpp prop_redirect.cpp)'''

new = '''# ---- 架构能力判定 ----
# ShadowHook 的 vendored 版本只带 arm/arm64 的 **inline hook** 后端。
#
# arm 上用它（inline hook 能连 dlsym 直接调用一起拦）。
# x86/x86_64 上改用 **PLT/GOT 重定位 hook**（plt_hook.cpp）：不改指令，只改各 so
# 的 GOT 表项。覆盖"通过 PLT 调用 libc"的绝大多数路径，足以让模拟器做真实验证，
# 不再只是盲跑规则表。
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(SH_ARCH "arm64")
    set(OBX_HAS_HOOK 1)
    set(OBX_HAS_PLT_HOOK 0)
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(SH_ARCH "arm")
    set(OBX_HAS_HOOK 1)
    set(OBX_HAS_PLT_HOOK 0)
else()
    set(OBX_HAS_HOOK 0)
    set(OBX_HAS_PLT_HOOK 1)
endif()

set(OBX_SRC io_redirect.cpp prop_redirect.cpp plt_hook.cpp)'''
assert old in s
s = s.replace(old, new, 1)

old2 = '''target_compile_definitions(opengbox-io PRIVATE OBX_HAS_HOOK=${OBX_HAS_HOOK})'''
new2 = '''target_compile_definitions(opengbox-io PRIVATE
        OBX_HAS_HOOK=${OBX_HAS_HOOK}
        OBX_HAS_PLT_HOOK=${OBX_HAS_PLT_HOOK})'''
assert old2 in s
s = s.replace(old2, new2, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('CMakeLists: PLT 后端已启用（非 arm）')

# ---------- 2) 把 22 个 inline hook 调用改成统一宏 ----------
def hookize(path, proxy_pairs):
    txt = io.open(path, encoding='utf-8').read()
    for sym, proxy in proxy_pairs:
        old_line = ('    shadowhook_hook_sym_name("libc.so", "%s", (void *) %s, (void **) &orig_%s);'
                    % (sym, proxy, proxy.replace('proxy_', '')))
        new_line = '    OBX_HOOK_SYM("%s", %s);' % (sym, proxy)
        txt = txt.replace(old_line, new_line)
    return txt

P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\io_redirect.cpp'
s2 = io.open(P2, encoding='utf-8').read()

pairs = [
    ("open", "proxy_open"), ("open64", "proxy_open64"), ("__open_2", "proxy___open_2"),
    ("openat", "proxy_openat"), ("fopen", "proxy_fopen"), ("fopen64", "proxy_fopen64"),
    ("stat", "proxy_stat"), ("lstat", "proxy_lstat"), ("access", "proxy_access"),
    ("readlink", "proxy_readlink"), ("mkdir", "proxy_mkdir"), ("mkdirat", "proxy_mkdirat"),
    ("unlink", "proxy_unlink"), ("unlinkat", "proxy_unlinkat"), ("rmdir", "proxy_rmdir"),
    ("rename", "proxy_rename"), ("renameat", "proxy_renameat"),
    ("truncate", "proxy_truncate"), ("opendir", "proxy_opendir"),
    ("statfs", "proxy_statfs"), ("__statfs", "proxy___statfs"), ("realpath", "proxy_realpath"),
]
for sym, proxy in pairs:
    old_line = ('    shadowhook_hook_sym_name("libc.so", "%s", (void *) %s, (void **) &orig_%s);'
                % (sym, proxy, proxy[len('proxy_'):]))
    new_line = '    OBX_HOOK_SYM("%s", %s);' % (sym, proxy)
    assert old_line in s2, 'missing: %s' % old_line
    s2 = s2.replace(old_line, new_line, 1)

# uid 两个特殊（需要返回值判断）
old_uid = '''    // uid 伪造：应用侧 getuid() 拿到的是容器分配的假值，而不是宿主 uid
    void *uid_stub = shadowhook_hook_sym_name("libc.so", "getuid", (void *) proxy_getuid,
                                              (void **) &orig_getuid);
    shadowhook_hook_sym_name("libc.so", "geteuid", (void *) proxy_geteuid, (void **) &orig_geteuid);
    g_uid_hooked.store(uid_stub != nullptr);
    LOGI("uid hook: %s", uid_stub != nullptr ? "installed" : "failed");'''
new_uid = '''    // uid 伪造：应用侧 getuid() 拿到的是容器分配的假值，而不是宿主 uid
    int uid_ok = OBX_HOOK_SYM("getuid", proxy_getuid);
    OBX_HOOK_SYM("geteuid", proxy_geteuid);
    g_uid_hooked.store(uid_ok > 0);
    LOGI("uid hook: %s", uid_ok > 0 ? "installed" : "failed");'''
assert old_uid in s2
s2 = s2.replace(old_uid, new_uid, 1)

# 把两段 `#if OBX_HAS_HOOK` 换成统一后端判定
s2 = s2.replace('''#if OBX_HAS_HOOK
    int rc = shadowhook_init(SHADOWHOOK_MODE_UNIQUE, false);
    if (rc != 0) {
        LOGI("shadowhook_init failed: %d", rc);
        return JNI_VERSION_1_6;
    }
#else
    LOGI("opengbox-io: 本 ABI 无 inline hook 后端（ShadowHook 只带 arm/arm64），"
         "规则表与属性表照常可用，但不会接到 libc 上");
#endif

#if OBX_HAS_HOOK''',
'''#if OBX_HAS_HOOK
    int rc = shadowhook_init(SHADOWHOOK_MODE_UNIQUE, false);
    if (rc != 0) {
        LOGI("shadowhook_init failed: %d", rc);
        return JNI_VERSION_1_6;
    }
#elif OBX_HAS_PLT_HOOK
    LOGI("opengbox-io: 使用 PLT/GOT 重定位后端（本 ABI 无 inline hook）");
#endif

#if OBX_HAS_HOOK || OBX_HAS_PLT_HOOK''', 1)

s2 = s2.replace('''    obx_prop_init();

#if OBX_HAS_HOOK
    LOGI("opengbox-io loaded（inline hook 后端已启用：open/stat/写路径 + getuid）");
#else
    LOGI("opengbox-io loaded（降级模式：本 ABI 无 inline hook 后端，规则表/属性表可用但不接管 libc）");
#endif''',
'''    obx_prop_init();

#if OBX_HAS_HOOK
    LOGI("opengbox-io loaded（inline hook 后端：open/stat/写路径 + getuid）");
#elif OBX_HAS_PLT_HOOK
    LOGI("opengbox-io loaded（PLT/GOT hook 后端：open/stat/写路径 + getuid）");
#else
    LOGI("opengbox-io loaded（无 hook 后端）");
#endif''', 1)

# 在 #include 区之后定义宏
anchor = '#if OBX_HAS_HOOK\n#include "shadowhook.h"'
assert anchor in s2
macro_def = '''// 两个后端共用一套调用点：arm 走 inline hook，非 arm 走 PLT/GOT 重定位
#if OBX_HAS_HOOK
#define OBX_HOOK_SYM(sym, proxy) \\
    (shadowhook_hook_sym_name("libc.so", sym, (void *) (proxy), (void **) &orig_##proxy) != nullptr ? 1 : 0)
#define OBX_HOOK_INSTALLED 1
#elif OBX_HAS_PLT_HOOK
#define OBX_HOOK_SYM(sym, proxy) \\
    obx_plt_hook(sym, (void *) (proxy), (void **) &orig_##proxy)
#define OBX_HOOK_INSTALLED 1
#else
#define OBX_HOOK_SYM(sym, proxy) 0
#define OBX_HOOK_INSTALLED 0
#endif

#if OBX_HAS_PLT_HOOK
extern "C" int obx_plt_hook(const char *symbol, void *replacement, void **original_out);
extern "C" int obx_plt_rescan(const char *symbol, void *replacement, void **original_out);
#endif

''' + anchor
s2 = s2.replace(anchor, macro_def, 1)

io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('io_redirect: 统一到 OBX_HOOK_SYM 宏')

# ---------- 3) prop_redirect：PLT 分支 ----------
P3 = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\prop_redirect.cpp'
s3 = io.open(P3, encoding='utf-8').read()
old3 = '''extern "C" void obx_prop_init(void) {
#if OBX_HAS_HOOK
    shadowhook_hook_sym_name("libc.so", "__system_property_get",
                             (void *) proxy_prop_get, (void **) &orig_prop_get);
#endif
    LOGI("property hook installed");
}'''
new3 = '''extern "C" void obx_prop_init(void) {
#if OBX_HAS_HOOK
    shadowhook_hook_sym_name("libc.so", "__system_property_get",
                             (void *) proxy_prop_get, (void **) &orig_prop_get);
    LOGI("property hook installed（inline）");
#elif OBX_HAS_PLT_HOOK
    int n = obx_plt_hook("__system_property_get",
                         (void *) proxy_prop_get, (void **) &orig_prop_get);
    LOGI("property hook installed（plt，改写 %d 处）", n);
#else
    LOGI("property hook: 无可用后端");
#endif
}'''
assert old3 in s3
s3 = s3.replace(old3, new3, 1)

old3b = '''#if OBX_HAS_HOOK'''
s3 = s3.replace('#if OBX_HAS_HOOK\n#include "shadowhook.h"',
                '''#if OBX_HAS_PLT_HOOK
extern "C" int obx_plt_hook(const char *symbol, void *replacement, void **original_out);
#endif

#if OBX_HAS_HOOK
#include "shadowhook.h"''', 1)
io.open(P3, 'w', encoding='utf-8', newline='\n').write(s3)
print('prop_redirect: PLT 分支已接入')
