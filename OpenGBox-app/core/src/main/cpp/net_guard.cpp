// 网络探测阻断（对应 GBox 的 addBlockedInetAddress / addBlockedInet6Address）。
//
// 风控常用手法之一是让应用去连内网/回环地址，看能不能连上：
// 连得上说明运行在真实家庭网络里，连不上（或行为异常）就可能是代理/云手机/容器。
//
// 这里 hook `connect`，命中黑名单就直接返回 ECONNREFUSED。
//
// 注意两条纪律（都是踩过的坑）：
//   1. connect 是极高频调用，**不能**在拦截路径里打日志 —— liblog 内部会读系统属性，
//      而属性读取又被我们 hook 了，等于给每个连接加一次属性查询，还会递归。
//   2. 规则查表用读写锁 + 快照，避免热路径上的长时间持锁。

#include <jni.h>

#include <arpa/inet.h>
#include <cerrno>
#include <unistd.h>
#include <cstring>
#include <mutex>
#include <shared_mutex>
#include <string>
#include <vector>

#include <netinet/in.h>
#include <sys/socket.h>

#if OBX_HAS_PLT_HOOK
extern "C" int obx_plt_hook(const char *symbol, void *replacement, void **original_out);
#endif

#if OBX_HAS_HOOK
#include "shadowhook.h"
#endif

#define LOG_TAG "OpenGBoxNet"
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {

struct Cidr4 {
    uint32_t base;   // 网络序已转成主机序
    uint32_t mask;
};

std::shared_mutex g_net_mutex;
std::vector<Cidr4> g_blocked4;

int (*orig_connect)(int, const struct sockaddr *, socklen_t) = nullptr;

/** "a.b.c.d/len" → Cidr4。解析失败返回 false。 */
bool parseCidr(const std::string &text, Cidr4 *out) {
    const auto slash = text.find('/');
    const std::string ipPart = slash == std::string::npos ? text : text.substr(0, slash);
    int prefix = 32;
    if (slash != std::string::npos) {
        prefix = atoi(text.c_str() + slash + 1);
    }
    if (prefix < 0 || prefix > 32) return false;

    struct in_addr addr {};
    if (inet_pton(AF_INET, ipPart.c_str(), &addr) != 1) return false;

    const uint32_t mask = prefix == 0 ? 0u : (0xffffffffu << (32 - prefix));
    out->mask = mask;
    out->base = ntohl(addr.s_addr) & mask;
    return true;
}

bool blocked4(uint32_t hostOrderAddr) {
    std::shared_lock<std::shared_mutex> lock(g_net_mutex);
    for (const auto &c : g_blocked4) {
        if ((hostOrderAddr & c.mask) == c.base) return true;
    }
    return false;
}

}  // namespace

extern "C" int proxy_connect(int fd, const struct sockaddr *addr, socklen_t len) {
    // 只处理 IPv4：IPv6 的内网判定（fc00::/7、::1）先留着，命中率低
    if (addr != nullptr && addr->sa_family == AF_INET && len >= sizeof(struct sockaddr_in)) {
        const auto *in4 = reinterpret_cast<const struct sockaddr_in *>(addr);
        const uint32_t host = ntohl(in4->sin_addr.s_addr);
        if (blocked4(host)) {
            errno = ECONNREFUSED;
            return -1;
        }
    }
    return orig_connect != nullptr ? orig_connect(fd, addr, len) : -1;
}

extern "C" void obx_net_init(void) {
#if OBX_HAS_HOOK
    shadowhook_hook_sym_name("libc.so", "connect", (void *) proxy_connect,
                             (void **) &orig_connect);
    LOGI("net guard installed（inline）");
#elif OBX_HAS_PLT_HOOK
    int n = obx_plt_hook("connect", (void *) proxy_connect, (void **) &orig_connect);
    LOGI("net guard installed（plt，改写 %d 处）", n);
#else
    LOGI("net guard: 无可用后端");
#endif
}

extern "C" {

/** 下发一条黑名单网段（CIDR 文本，如 "127.0.0.0/8"）。 */
JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeBlockCidr(
        JNIEnv *env, jobject thiz, jstring cidr) {
    (void) thiz;
    if (cidr == nullptr) return JNI_FALSE;
    const char *c = env->GetStringUTFChars(cidr, nullptr);
    std::string text = c == nullptr ? "" : c;
    if (c != nullptr) env->ReleaseStringUTFChars(cidr, c);

    Cidr4 parsed{};
    if (!parseCidr(text, &parsed)) return JNI_FALSE;
    {
        std::unique_lock<std::shared_mutex> lock(g_net_mutex);
        g_blocked4.push_back(parsed);
    }
    LOGI("block cidr: %s", text.c_str());
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeClearBlockedCidrs(
        JNIEnv *env, jobject thiz) {
    (void) env;
    (void) thiz;
    std::unique_lock<std::shared_mutex> lock(g_net_mutex);
    g_blocked4.clear();
}

/** 当前黑名单条数（自检用）。 */
JNIEXPORT jint JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeBlockedCidrCount(
        JNIEnv *env, jobject thiz) {
    (void) env;
    (void) thiz;
    std::shared_lock<std::shared_mutex> lock(g_net_mutex);
    return static_cast<jint>(g_blocked4.size());
}

/**
 * 自检：对指定 IPv4 目标建一个 socket 并 connect，返回 errno。
 *
 * 这个调用会经过我们自己的 proxy_connect（本 so 的 GOT 也被改写），
 * 所以能直接反映黑名单是否生效：被拦时 errno = ECONNREFUSED(111)。
 */
JNIEXPORT jint JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeTestConnect(
        JNIEnv *env, jobject thiz, jstring host, jint port) {
    (void) thiz;
    if (host == nullptr) return -1;
    const char *h = env->GetStringUTFChars(host, nullptr);
    std::string hostStr = h == nullptr ? "" : h;
    if (h != nullptr) env->ReleaseStringUTFChars(host, h);

    struct sockaddr_in addr {};
    addr.sin_family = AF_INET;
    addr.sin_port = htons(static_cast<uint16_t>(port));
    if (inet_pton(AF_INET, hostStr.c_str(), &addr.sin_addr) != 1) return -1;

    int fd = socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0) return -1;
    errno = 0;
    int rc = connect(fd, reinterpret_cast<struct sockaddr *>(&addr), sizeof(addr));
    int err = rc == 0 ? 0 : errno;
    close(fd);
    return err;
}

}  // extern "C"
