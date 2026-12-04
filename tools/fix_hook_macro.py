import io, re

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\io_redirect.cpp'
s = io.open(P, encoding='utf-8').read()

# 1) 宏：按短名拼 proxy_ / orig_
old_macro = '''#if OBX_HAS_HOOK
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
#endif'''
new_macro = '''// 用法：OBX_HOOK_SYM("open", open) —— 第二个参数是**函数短名**，
// 宏自己拼出去 proxy_<name> 与 orig_<name>
#if OBX_HAS_HOOK
#define OBX_HOOK_SYM(sym, name) \\
    (shadowhook_hook_sym_name("libc.so", sym, (void *) proxy_##name, (void **) &orig_##name) != nullptr ? 1 : 0)
#define OBX_HOOK_INSTALLED 1
#elif OBX_HAS_PLT_HOOK
#define OBX_HOOK_SYM(sym, name) \\
    obx_plt_hook(sym, (void *) proxy_##name, (void **) &orig_##name)
#define OBX_HOOK_INSTALLED 1
#else
#define OBX_HOOK_SYM(sym, name) 0
#define OBX_HOOK_INSTALLED 0
#endif'''
assert old_macro in s
s = s.replace(old_macro, new_macro, 1)

# 2) 调用点：OBX_HOOK_SYM("x", proxy_x) -> OBX_HOOK_SYM("x", x)
s = re.sub(r'OBX_HOOK_SYM\("([^"]+)",\s*proxy_([A-Za-z0-9_]+)\)',
           r'OBX_HOOK_SYM("\1", \2)', s)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)

calls = re.findall(r'OBX_HOOK_SYM\("([^"]+)",\s*([A-Za-z0-9_]+)\)', s)
print('rewritten %d call sites' % len(calls))
for c in calls[:5]:
    print('   ', c)
