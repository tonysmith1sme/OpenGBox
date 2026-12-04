import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\io_redirect.cpp'
s = io.open(P, encoding='utf-8').read()

# 1) 递归保护标志
old = '''// 把 /proc/self/maps 过滤后写入临时文件，返回其 fd。
int open_filtered_proc(const char *path, int flags) {'''
new = '''// 递归保护。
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
    ProcFilterGuard guard;'''
assert old in s
s = s.replace(old, new, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('io_redirect: proc 过滤递归保护已加入')
