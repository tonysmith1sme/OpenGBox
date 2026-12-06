# -*- coding: utf-8 -*-
"""给 net_guard.cpp 的 connect 兜底加真正的转发（UTF-8 安全，不用 PowerShell 改文件）。"""
import io

PATH = r"E:\OpenGBox\OpenGBox-app\core\src\main\cpp\net_guard.cpp"

with io.open(PATH, "r", encoding="utf-8") as f:
    src = f.read()

# 1) includes
if "<sys/syscall.h>" not in src:
    src = src.replace(
        "#include <sys/socket.h>",
        "#include <sys/socket.h>\n#include <sys/syscall.h>\n#include <dlfcn.h>",
        1,
    )

# 2) 兜底实现
anchor = "int (*orig_connect)(int, const struct sockaddr *, socklen_t) = nullptr;"
helper = anchor + """

/**
 * 取"真正的 connect"。
 *
 * 这里必须**兜底到底**：PLT 改写（obx_plt_hook）在部分 ABI / 依赖库上拿不到原函数指针，
 * `orig_connect` 就会一直是 null。老写法 `orig_connect ? orig_connect(...) : -1` 于是让
 * **每一条 TCP 连接都失败** —— 表现是 Play Store 首页永远"请重试"，而 logcat 里
 * 连一条 HTTP 请求都没有（请求根本没发出去）。
 *
 * 兜底顺序：PLT/shadowhook 拿到的指针 → dlsym(RTLD_NEXT) → 直接进内核 syscall。
 */
using ConnectFn = int (*)(int, const struct sockaddr *, socklen_t);

ConnectFn real_connect() {
    static ConnectFn resolved = nullptr;
    if (resolved != nullptr) return resolved;
    if (orig_connect != nullptr) {
        resolved = orig_connect;
        return resolved;
    }
    resolved = reinterpret_cast<ConnectFn>(dlsym(RTLD_NEXT, "connect"));
    if (resolved == nullptr) {
        resolved = [](int fd, const struct sockaddr *addr, socklen_t len) -> int {
            return static_cast<int>(syscall(__NR_connect, fd, addr, len));
        };
        LOGI("net guard: dlsym(connect) 也失败，改走 syscall");
    }
    return resolved;
}"""
if "real_connect()" not in src:
    src = src.replace(anchor, helper, 1)

# 3) 转发
src = src.replace(
    "return orig_connect != nullptr ? orig_connect(fd, addr, len) : -1;",
    "return real_connect()(fd, addr, len);",
)

with io.open(PATH, "w", encoding="utf-8", newline="\n") as f:
    f.write(src)

print("ok")
