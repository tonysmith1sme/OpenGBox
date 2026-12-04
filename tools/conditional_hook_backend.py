import io, re

# ---------- 1) io_redirect.cpp：条件化 shadowhook ----------
P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\io_redirect.cpp'
s = io.open(P, encoding='utf-8').read()

s = s.replace('#include "shadowhook.h"',
              '''#if OBX_HAS_HOOK
#include "shadowhook.h"
#endif''', 1)

# JNI_OnLoad 里的 shadowhook_init 与 hook 段整体条件化
old_init = '''    int rc = shadowhook_init(SHADOWHOOK_MODE_UNIQUE, false);
    if (rc != 0) {
        LOGI("shadowhook_init failed: %d", rc);
        return JNI_VERSION_1_6;
    }
'''
new_init = '''#if OBX_HAS_HOOK
    int rc = shadowhook_init(SHADOWHOOK_MODE_UNIQUE, false);
    if (rc != 0) {
        LOGI("shadowhook_init failed: %d", rc);
        return JNI_VERSION_1_6;
    }
#else
    LOGI("opengbox-io: 本 ABI 无 inline hook 后端（ShadowHook 只带 arm/arm64），"
         "规则表与属性表照常可用，但不会接到 libc 上");
#endif
'''
assert old_init in s
s = s.replace(old_init, new_init, 1)

# 包裹所有 shadowhook_hook_sym_name 调用
start = s.index('    shadowhook_hook_sym_name("libc.so", "open"')
end_marker = '''    obx_prop_init();'''
end = s.index(end_marker)
block = s[start:end]
s = s[:start] + '#if OBX_HAS_HOOK\n' + block + '#endif\n\n' + s[end:]

# setFakeUid：无后端时返回 false（避免"改了但没生效"的误报）
s = s.replace('''    g_fake_uid.store(uid, std::memory_order_relaxed);
    LOGI("fake uid -> %d", uid);
    return JNI_TRUE;''',
              '''    g_fake_uid.store(uid, std::memory_order_relaxed);
    LOGI("fake uid -> %d", uid);
#if OBX_HAS_HOOK
    return JNI_TRUE;
#else
    // 没有 hook 后端时 getuid() 拿到的仍是真实 uid，不能声称成功
    return JNI_FALSE;
#endif''', 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('io_redirect.cpp 已条件化')

# ---------- 2) prop_redirect.cpp：条件化 ----------
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\prop_redirect.cpp'
s2 = io.open(P2, encoding='utf-8').read()
if '#include "shadowhook.h"' in s2:
    s2 = s2.replace('#include "shadowhook.h"',
                    '''#if OBX_HAS_HOOK
#include "shadowhook.h"
#endif''', 1)

# 找到 hook 调用并条件化
m = re.search(r'\n(\s*shadowhook_hook_sym_name\(\s*"libc\.so",\s*"__system_property_get"[\s\S]*?;\n)', s2)
if m:
    s2 = s2[:m.start(1)] + '#if OBX_HAS_HOOK\n' + s2[m.start(1):m.end(1)] + '#endif\n' + s2[m.end(1):]
    print('prop_redirect.cpp hook 已条件化')
else:
    print('!! prop_redirect.cpp 未找到 hook 调用，需人工检查')

io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('prop_redirect.cpp 处理完成')
