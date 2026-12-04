import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\io_redirect.cpp'
s = io.open(P, encoding='utf-8').read()

# 1) 声明 readdir64
decl = 'struct dirent *(*orig_readdir)(DIR *) = nullptr;'
assert decl in s
s = s.replace(decl, decl + '\nstruct dirent *(*orig_readdir64)(DIR *) = nullptr;', 1)

# 2) 抽出过滤逻辑，两个 proxy 共用
old = '''static struct dirent *proxy_readdir(DIR *dir) {
    if (orig_readdir == nullptr) return nullptr;
    // 命中隐藏名的条目直接跳过，返回下一个
    while (true) {
        struct dirent *entry = orig_readdir(dir);
        if (entry == nullptr) return nullptr;
        if (!is_hidden_name(entry->d_name)) return entry;
    }
}'''
new = '''/** 过滤逻辑（readdir / readdir64 共用）。 */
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
}'''
assert old in s
s = s.replace(old, new, 1)

# 3) 注册 readdir64
old_hook = '''    // readdir 才能过滤条目；opendir 只负责打开
    OBX_HOOK_SYM("readdir", readdir);'''
new_hook = '''    // readdir 才能过滤条目；opendir 只负责打开。
    // 两个都要：Java/新代码走 readdir64，C 老代码走 readdir
    OBX_HOOK_SYM("readdir", readdir);
    OBX_HOOK_SYM("readdir64", readdir64);'''
assert old_hook in s
s = s.replace(old_hook, new_hook, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('io_redirect: readdir64 已加入')
